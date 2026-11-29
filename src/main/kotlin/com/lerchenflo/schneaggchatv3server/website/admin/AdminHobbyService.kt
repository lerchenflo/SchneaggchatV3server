package com.lerchenflo.schneaggchatv3server.website.admin

import com.lerchenflo.schneaggchatv3server.hobbies.HobbyLookupService
import com.lerchenflo.schneaggchatv3server.hobbies.HobbyService
import com.lerchenflo.schneaggchatv3server.hobbies.model.AdminHobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.hobbies.model.isCategory
import com.lerchenflo.schneaggchatv3server.hobbies.model.toAdminHobbyResponse
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock

/**
 * Hobby catalog cleanup on the admin page: translate, add categories and hobbies (a sub-hobby below
 * a hobby is how a hobby gets split), move. Every change gets a new catalog version and goes out as
 * `hobbycatalogchange`, so the apps pull it with their catalog sync.
 */
@Service
class AdminHobbyService(
    private val hobbyLookupService: HobbyLookupService,
    private val hobbyService: HobbyService,
    private val userLookupService: UserLookupService,
    private val versionCounterService: VersionCounterService,
    private val notificationService: NotificationService,
) {

    /** Names of one entry, as the admin page sends them. */
    data class Names(
        val nameEn: String,
        val nameDe: String?,
        val nameIt: String?,
        val nameDeAt: String?,
    )

    fun listAll(): List<AdminHobbyResponse> {
        val all = hobbyLookupService.findAll()
        val creators = userLookupService.findAllById(all.map { it.createdBy }.distinct())
            .associate { it.id to it.username }

        return all
            .sortedWith(compareBy<Hobby>({ it.deleted }, { it.parentId ?: "" }, { it.nameEn.lowercase() }))
            .map { it.toAdminHobbyResponse(creators[it.createdBy]) }
    }

    /**
     * A new category ([parentId] null, both flags required, not both false) or a new hobby below any
     * live entry of a hobby category. Admin entries get the slug [id] the admin picks.
     */
    fun create(
        adminId: ObjectId,
        id: String,
        parentId: String?,
        names: Names,
        forHobbies: Boolean?,
        forEvents: Boolean?,
    ): AdminHobbyResponse {
        require(SLUG.matches(id) && id.length <= MAX_ID_LENGTH) { "Invalid id (lowercase letters, digits and dashes)" }
        val cleaned = cleanNames(names)
        if (hobbyLookupService.findById(id) != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Id already used")
        }

        if (parentId == null) {
            requireCategoryFlags(forHobbies, forEvents)
        } else {
            val catalog = liveCatalog()
            val parent = catalog[parentId]
            require(parent != null) { "Parent not found" }
            require(catalog.rootOf(parent)?.forHobbies == true) { "Parent must be in a hobby category" }
        }

        val now = Clock.System.now()
        val created = versionCounterService.withVersion(SyncCollection.HOBBIES) { version ->
            hobbyLookupService.insert(
                Hobby(
                    id = id,
                    parentId = parentId,
                    nameEn = cleaned.nameEn,
                    nameDe = cleaned.nameDe,
                    nameIt = cleaned.nameIt,
                    nameDeAt = cleaned.nameDeAt,
                    forHobbies = forHobbies.takeIf { parentId == null },
                    forEvents = forEvents.takeIf { parentId == null },
                    version = version,
                    createdBy = adminId,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
        notificationService.notifyHobbyCatalogChange(created.version)
        return created.toAdminHobbyResponse(userLookupService.findById(adminId)?.username)
    }

    /** Names (translations) and, on a category, its flags. */
    fun update(id: String, names: Names, forHobbies: Boolean?, forEvents: Boolean?): AdminHobbyResponse {
        val existing = requireLive(id)
        val cleaned = cleanNames(names)

        if (existing.isCategory) {
            requireCategoryFlags(forHobbies, forEvents)
            if (existing.forHobbies == true && forHobbies == false) {
                require(liveCatalog().values.none { it.parentId == id }) { "Category still has hobbies" }
            }
        }

        return saveChanged(
            existing.copy(
                nameEn = cleaned.nameEn,
                nameDe = cleaned.nameDe,
                nameIt = cleaned.nameIt,
                nameDeAt = cleaned.nameDeAt,
                forHobbies = if (existing.isCategory) forHobbies else null,
                forEvents = if (existing.isCategory) forEvents else null,
            )
        )
    }

    /** Moves a hobby below another live entry of a hobby category. Categories never move; no cycles. */
    fun move(id: String, newParentId: String): AdminHobbyResponse {
        val existing = requireLive(id)
        require(!existing.isCategory) { "Categories can not be moved" }

        val catalog = liveCatalog()
        val newParent = catalog[newParentId]
        require(newParent != null) { "Parent not found" }
        require(newParentId !in hobbyService.expandToSubtrees(setOf(id))) { "Can not move a hobby below itself" }
        require(catalog.rootOf(newParent)?.forHobbies == true) { "Parent must be in a hobby category" }

        return saveChanged(existing.copy(parentId = newParentId))
    }

    /** Saves [changed] with a new version and broadcasts it; a no-op edit writes nothing. */
    private fun saveChanged(changed: Hobby): AdminHobbyResponse {
        val stored = hobbyLookupService.findById(changed.id)
        val creatorName = userLookupService.findById(changed.createdBy)?.username
        if (stored == changed) return changed.toAdminHobbyResponse(creatorName)

        val saved = versionCounterService.withVersion(SyncCollection.HOBBIES) { version ->
            hobbyLookupService.save(changed.copy(version = version, updatedAt = Clock.System.now()))
        }
        notificationService.notifyHobbyCatalogChange(saved.version)
        return saved.toAdminHobbyResponse(creatorName)
    }

    private fun requireLive(id: String): Hobby {
        val hobby = hobbyLookupService.findById(id)
        if (hobby == null || hobby.deleted) throw ResponseStatusException(HttpStatus.NOT_FOUND, "Hobby not found")
        return hobby
    }

    private fun requireCategoryFlags(forHobbies: Boolean?, forEvents: Boolean?) {
        require(forHobbies != null && forEvents != null) { "A category needs forHobbies and forEvents" }
        require(forHobbies || forEvents) { "A category must be for hobbies, events or both" }
    }

    private fun cleanNames(names: Names): Names {
        val nameEn = hobbyService.cleanName(names.nameEn) ?: throw IllegalArgumentException("Name required")
        val nameDe = hobbyService.cleanName(names.nameDe)
        val nameDeAt = hobbyService.cleanName(names.nameDeAt)
        require(nameDeAt == null || nameDe != null) { "Austrian name needs a German name" }
        return Names(nameEn = nameEn, nameDe = nameDe, nameIt = hobbyService.cleanName(names.nameIt), nameDeAt = nameDeAt)
    }

    private fun liveCatalog(): Map<String, Hobby> = hobbyLookupService.findAllLive().associateBy { it.id }

    /** The category [entry] hangs below (itself for a category), null for a broken parent chain. */
    private fun Map<String, Hobby>.rootOf(entry: Hobby): Hobby? {
        var current = entry
        repeat(MAX_DEPTH) {
            if (current.isCategory) return current
            current = this[current.parentId] ?: return null
        }
        return null
    }

    private companion object {
        const val MAX_ID_LENGTH = 40
        const val MAX_DEPTH = 20
        // Same rule as the seed ids
        val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    }
}
