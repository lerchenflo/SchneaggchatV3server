package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.mapping.Document
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rules for names in the database (docs/database-names-plan.md), for every stored class. */
class DatabaseNamesTest {

    /** What a collection is needed for, the first part of its name. A new area is added here on purpose. */
    private val areas = setOf(
        "announcements", "chats", "events", "feedback", "games", "map", "messages", "server", "tags", "users", "website",
    )

    private val stored: List<Class<*>> = ClassPathScanningCandidateComponentProvider(false)
        .apply { addIncludeFilter(AnnotationTypeFilter(Document::class.java)) }
        .findCandidateComponents("com.lerchenflo.schneaggchatv3server")
        .map { Class.forName(it.beanClassName) }

    private fun nameOf(type: Class<*>) = type.getAnnotation(Document::class.java).run { collection.ifEmpty { value } }

    @Test
    fun `every collection name starts with its area`() {
        assertTrue(stored.size >= 30, "only ${stored.size} stored classes found")
        val wrong = stored.filterNot { nameOf(it).matches(Regex("[a-z]+(_[a-z]+)*")) && nameOf(it).substringBefore('_') in areas }
        assertEquals(emptyList(), wrong.map { "${it.simpleName}: '${nameOf(it)}'" })
        assertEquals(stored.size, stored.map(::nameOf).toSet().size, "two classes share a collection")
    }

    @Test
    fun `every stored class has a short alias of its own`() {
        val aliases = stored.associate { it.simpleName to it.getAnnotation(TypeAlias::class.java)?.value }
        assertEquals(emptyMap(), aliases.filterValues { it.isNullOrBlank() || '.' in it })
        assertEquals(aliases.size, aliases.values.toSet().size, "two classes share an alias")
    }

    @Test
    fun `no collection name is typed out a second time`() {
        // Only names with "_": "messages" or "users" are ordinary words too
        val names = stored.map(::nameOf).filter { '_' in it }
        val typed = File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().filter { line -> "@Document" !in line && names.any { "\"$it\"" in line } }.map { "${file.name}: ${it.trim()}" }
        }.toList()
        assertEquals(emptyList(), typed, "take it from the class: mongoTemplate.getCollectionName<T>()")
    }
}
