@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.core.MongoConfig
import com.lerchenflo.schneaggchatv3server.chat.extensions.ExtensionItemData
import com.lerchenflo.schneaggchatv3server.chat.extensions.ChatExtensionController
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.*
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import org.bson.Document
import org.bson.types.ObjectId
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.convert.MappingMongoConverter
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver
import org.springframework.data.mongodb.core.mapping.MongoMappingContext
import tools.jackson.databind.json.JsonMapper
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@DisplayName("Group extension model Tests")
class ChatExtensionModelTest {

    private val userA = ObjectId()
    private val userB = ObjectId()

    // Same conversions as the app, without a database
    private val converter: MappingMongoConverter = run {
        val conversions = MongoConfig().customConversions()
        val context = MongoMappingContext().apply {
            setSimpleTypeHolder(conversions.simpleTypeHolder)
            afterPropertiesSet()
        }
        MappingMongoConverter(NoOpDbRefResolver.INSTANCE, context).apply {
            setCustomConversions(conversions)
            afterPropertiesSet()
        }
    }

    // Jackson 3, like the Spring Boot 4 HTTP layer
    private val httpMapper = JsonMapper.builder().findAndAddModules().build()

    private fun extension(type: ChatExtensionType, settings: ExtensionSettings, vararg data: ExtensionItemData): ChatExtension {
        val now = Clock.System.now()
        return ChatExtension(
            chatId = ObjectId(),
            type = type,
            title = "Italien 2026",
            settings = settings,
            items = data.map { ChatExtensionItem(data = it, createdBy = userA, createdAt = now, updatedBy = userA, updatedAt = now) },
            createdBy = userA,
            createdAt = now,
            updatedBy = userA,
            updatedAt = now,
        )
    }

    private fun roundTrip(extension: ChatExtension): Pair<Document, ChatExtension> {
        val doc = Document()
        converter.write(extension, doc)
        return doc to converter.read(ChatExtension::class.java, doc)
    }

    // ===== MONGO MAPPING =====

    @Test
    @DisplayName("Every payload and settings type survives a Mongo round trip")
    fun `mongo round trip keeps all payloads`() {
        val payloads = listOf(
            extension(ChatExtensionType.SHARED_TEXT, ExtensionSettings.None,
                ExtensionItemData.SharedText("Hallo", listOf(ExtensionItemData.SharedText.WriterRun(5, userA.toHexString())))),
            extension(ChatExtensionType.SPLIT, ExtensionSettings.Split("CHF"),
                ExtensionItemData.SplitExpense(
                    title = "Pizza", amountCents = 4200, paidBy = userA.toHexString(),
                    shares = mapOf(userA.toHexString() to ExtensionItemData.SplitExpense.Share(1, 0), userB.toHexString() to ExtensionItemData.SplitExpense.Share(2, 500)),
                    date = 1L, isSettlement = true, emoji = "🍕",
                )),
            extension(ChatExtensionType.QUOTES, ExtensionSettings.None,
                ExtensionItemData.Quote(text = "Zemma!", saidByName = "Fabi", saidAt = 2L)),
            extension(ChatExtensionType.ROUTE_PLANNER, ExtensionSettings.Route("bike", 3L),
                ExtensionItemData.RoutePoint(coordinates = LatLong(47.4, 9.7), name = "Dornbirn", sortIndex = 0, kind = RoutePointKind.POI),
                ExtensionItemData.RoutePoint(coordinates = LatLong(47.5, 9.8), name = null, sortIndex = 1, kind = RoutePointKind.WAYPOINT),
                ExtensionItemData.RoutePoint(coordinates = LatLong(47.6, 9.9), name = "Bahnhof", sortIndex = 2, kind = RoutePointKind.TRANSFER,
                    continueTransportMode = "FOOT", pathId = ObjectId().toHexString()),
                ExtensionItemData.RoutePath(name = "Über den Pass", description = "schöner", transportMode = "MOTORBIKE",
                    fromItemId = ObjectId().toHexString(), toItemId = ObjectId().toHexString(), memberIds = listOf(userA.toHexString()))),
            extension(ChatExtensionType.GIFT_LIST, ExtensionSettings.GiftList(userB.toHexString(), "CHF"),
                ExtensionItemData.Gift(title = "Buch", priceCents = 5000, link = "https://example.com/buch", isImportant = true),
                ExtensionItemData.GiftVote(giftId = ObjectId().toHexString(), boughtAt = 4L, paidCents = 4500)),
        )

        payloads.forEach { original ->
            val (_, read) = roundTrip(original)
            assertEquals(original, read)
        }
    }

    @Test
    @DisplayName("Stored document uses _id for items, _class discriminators and no derived fields")
    fun `mongo document shape`() {
        val original = extension(ChatExtensionType.SPLIT, ExtensionSettings.Split(),
            ExtensionItemData.SplitExpense(title = "Pizza", amountCents = 100, paidBy = userA.toHexString(),
                shares = mapOf(userA.toHexString() to ExtensionItemData.SplitExpense.Share()), date = 1L))
        val (doc, _) = roundTrip(original)

        val item = doc.getList("items", Document::class.java).single()
        assertEquals(original.items.single().id, item["_id"])
        val data = item["data"] as Document
        assertEquals("split_expense", data["_class"])
        assertEquals(false, data["isSettlement"])
        assertFalse(data.containsKey("extensionType"))
        assertEquals("split", (doc["settings"] as Document)["_class"])
    }

    @Test
    @DisplayName("Settings None is stored and read as {_class: none}")
    fun `mongo none settings`() {
        val (doc, read) = roundTrip(extension(ChatExtensionType.QUOTES, ExtensionSettings.None))
        assertEquals(Document("_class", "none"), doc["settings"])
        assertEquals(ExtensionSettings.None, read.settings)
    }

    // ===== HTTP JSON =====

    @Test
    @DisplayName("Item request without server-set fields and defaults is read")
    fun `http item request uses defaults`() {
        val shared = httpMapper.readValue(
            """{"extensionId":"${ObjectId().toHexString()}","itemId":null,"data":{"_class":"shared_text","text":"Hallo"}}""",
            ChatExtensionController.ItemRequest::class.java,
        )
        assertEquals(ExtensionItemData.SharedText("Hallo"), shared.data)

        val split = httpMapper.readValue(
            """{"extensionId":"${ObjectId().toHexString()}","data":{"_class":"split_expense","title":"Pizza","amountCents":100,"paidBy":"a","shares":{"a":{}},"date":1}}""",
            ChatExtensionController.ItemRequest::class.java,
        )
        assertEquals(ExtensionItemData.SplitExpense.Share(weight = 1, fixedCents = 0), (split.data as ExtensionItemData.SplitExpense).shares["a"])

        val route = httpMapper.readValue(
            """{"extensionId":"${ObjectId().toHexString()}","data":{"_class":"route_point","coordinates":{"lat":1.0,"long":2.0},"name":"X","sortIndex":0}}""",
            ChatExtensionController.ItemRequest::class.java,
        )
        assertEquals(RoutePointKind.STOP, (route.data as ExtensionItemData.RoutePoint).kind)

        val waypoint = httpMapper.readValue(
            """{"extensionId":"${ObjectId().toHexString()}","data":{"_class":"route_point","coordinates":{"lat":1.0,"long":2.0},"sortIndex":0,"kind":"WAYPOINT"}}""",
            ChatExtensionController.ItemRequest::class.java,
        )
        assertNull((waypoint.data as ExtensionItemData.RoutePoint).name)

        val path = httpMapper.readValue(
            """{"extensionId":"${ObjectId().toHexString()}","data":{"_class":"route_path","name":"Pass","fromItemId":"a","toItemId":"b"}}""",
            ChatExtensionController.ItemRequest::class.java,
        )
        assertEquals(ExtensionItemData.RoutePath(name = "Pass", fromItemId = "a", toItemId = "b"), path.data)
    }

    @Test
    @DisplayName("Extension request reads none settings")
    fun `http extension request none settings`() {
        val request = httpMapper.readValue(
            """{"chatId":"${ObjectId().toHexString()}","type":"QUOTES","title":"Q","settings":{"_class":"none"}}""",
            ChatExtensionController.ExtensionRequest::class.java,
        )
        assertEquals(ExtensionSettings.None, request.settings)
    }

    @Test
    @DisplayName("Response JSON has the contract keys")
    fun `http response shape`() {
        val response = extension(ChatExtensionType.SPLIT, ExtensionSettings.Split(),
            ExtensionItemData.SplitExpense(title = "Pizza", amountCents = 100, paidBy = userA.toHexString(),
                shares = mapOf(userA.toHexString() to ExtensionItemData.SplitExpense.Share()), date = 1L)
        ).toChatExtensionResponse()

        val json = httpMapper.readTree(httpMapper.writeValueAsString(response))
        assertEquals("SPLIT", json["type"].asString())
        assertTrue(json.has("chatId"))
        assertFalse(json.has("ownerId") || json.has("ownerType"))
        assertEquals("split", json["settings"]["_class"].asString())
        val data = json["items"][0]["data"]
        assertEquals("split_expense", data["_class"].asString())
        assertTrue(data.has("isSettlement"))
        assertFalse(data.has("extensionType"))
        assertEquals("""{"_class":"none"}""", httpMapper.writeValueAsString(ExtensionSettings.None as ExtensionSettings))
    }

    // ===== SHARED TEXT WRITERS =====

    private val a = "a"
    private val b = "b"
    private fun runs(vararg pairs: Pair<Int, String>) = pairs.map { ExtensionItemData.SharedText.WriterRun(it.first, it.second) }
    private fun write(previous: ExtensionItemData.SharedText?, text: String, by: String) =
        ExtensionItemData.SharedText(text).prepareForSave(previous, by) as ExtensionItemData.SharedText

    @Test
    @DisplayName("First text belongs to its writer")
    fun `writers on create`() {
        assertEquals(runs(5 to a), write(null, "Hallo", a).writers)
        assertEquals(emptyList<ExtensionItemData.SharedText.WriterRun>(), write(null, "", a).writers)
    }

    @Test
    @DisplayName("Insert, append, delete and replace keep the other writers")
    fun `writers on edit`() {
        val first = write(null, "Hallo zemma", a)
        assertEquals(runs(6 to a, 3 to b, 5 to a), write(first, "Hallo du zemma", b).writers)   // insert "du "
        assertEquals(runs(11 to a, 1 to b), write(first, "Hallo zemma!", b).writers)           // append
        assertEquals(runs(5 to a), write(first, "Hallo", b).writers)                           // delete end
        assertEquals(runs(6 to a, 2 to b, 3 to a), write(first, "Hallo dumma", b).writers)    // replace "ze" -> "du"
        assertEquals(runs(14 to a), write(first, "Hallo du zemma", a).writers)                 // own edit merges
    }

    @Test
    @DisplayName("An emoji is never split between two writers")
    fun `writers keep surrogate pairs whole`() {
        val first = write(null, "x😀", a)
        val edited = write(first, "x😃", b)
        assertEquals(runs(1 to a, 2 to b), edited.writers)
        assertEquals(edited.text.length, edited.writers.sumOf { it.length })
    }

    // ===== VALIDATION =====

    @Test
    @DisplayName("Split rules: fixed amounts, weights and transfers")
    fun `split validation`() {
        fun expense(shares: Map<String, ExtensionItemData.SplitExpense.Share>, amount: Long = 1000, settlement: Boolean = false) =
            ExtensionItemData.SplitExpense(title = if (settlement) "" else "X", amountCents = amount, paidBy = a, shares = shares, date = 0, isSettlement = settlement)

        assertTrue(expense(mapOf(a to ExtensionItemData.SplitExpense.Share(1, 300), b to ExtensionItemData.SplitExpense.Share(2, 0))).validate().isEmpty())
        assertTrue(expense(mapOf(a to ExtensionItemData.SplitExpense.Share(0, 400), b to ExtensionItemData.SplitExpense.Share(0, 600))).validate().isEmpty())
        assertFalse(expense(mapOf(a to ExtensionItemData.SplitExpense.Share(0, 400))).validate().isEmpty())            // rest has nowhere to go
        assertFalse(expense(mapOf(a to ExtensionItemData.SplitExpense.Share(1, 2000))).validate().isEmpty())           // fixed above total
        assertTrue(expense(mapOf(b to ExtensionItemData.SplitExpense.Share()), settlement = true).validate().isEmpty())
        assertFalse(expense(mapOf(a to ExtensionItemData.SplitExpense.Share()), settlement = true).validate().isEmpty()) // transfer to the payer
    }

    @Test
    @DisplayName("Route points: name optional only for WAYPOINT, continueTransportMode only on TRANSFER")
    fun `route point validation`() {
        fun point(kind: RoutePointKind, name: String?, continueMode: String? = null) =
            ExtensionItemData.RoutePoint(coordinates = LatLong(47.0, 9.0), name = name, sortIndex = 0, kind = kind, continueTransportMode = continueMode)
        fun prepared(point: ExtensionItemData.RoutePoint) = point.prepareForSave(null, a) as ExtensionItemData.RoutePoint

        assertTrue(point(RoutePointKind.WAYPOINT, null).validate().isEmpty())
        assertNull(prepared(point(RoutePointKind.WAYPOINT, "  ")).name)                  // blank drive-through -> no name
        assertEquals("Feldkirch", prepared(point(RoutePointKind.WAYPOINT, "Feldkirch")).name)
        assertFalse(point(RoutePointKind.STOP, null).validate().isEmpty())
        assertFalse(point(RoutePointKind.TRANSFER, " ").validate().isEmpty())
        assertFalse(point(RoutePointKind.WAYPOINT, "x".repeat(101)).validate().isEmpty())

        assertEquals("FOOT", prepared(point(RoutePointKind.TRANSFER, "Bahnhof", "FOOT")).continueTransportMode)
        assertNull(prepared(point(RoutePointKind.STOP, "Bahnhof", "FOOT")).continueTransportMode) // cleared off TRANSFER
        assertFalse(point(RoutePointKind.TRANSFER, "Bahnhof", "x".repeat(31)).validate().isEmpty())
    }

    @Test
    @DisplayName("Route paths: limits, members and item references")
    fun `route path validation`() {
        val from = ObjectId().toHexString()
        val to = ObjectId().toHexString()
        val path = ExtensionItemData.RoutePath(name = "Pass", fromItemId = from, toItemId = to, memberIds = listOf(a, b))

        assertTrue(path.validate().isEmpty())
        assertTrue(path.copy(toItemId = from).validate().isEmpty())                       // loop back to the same point
        assertFalse(path.copy(name = " ").validate().isEmpty())
        assertFalse(path.copy(fromItemId = "nope").validate().isEmpty())
        assertFalse(path.copy(memberIds = listOf(a, a)).validate().isEmpty())
        assertEquals(setOf(a, b), path.referencedUserIds())
        assertEquals(listOf(from, to), path.referencedItems().map { it.itemId })
        assertTrue(path.referencedItems().all { it.type == ExtensionItemData.RoutePoint::class })

        val pathId = ObjectId().toHexString()
        val point = ExtensionItemData.RoutePoint(coordinates = LatLong(47.0, 9.0), name = "X", sortIndex = 0, pathId = pathId)
        assertEquals(listOf(ExtensionItemData.ItemReference("pathId", pathId, ExtensionItemData.RoutePath::class)), point.referencedItems())
        assertTrue(point.copy(pathId = null).referencedItems().isEmpty())
    }

    @Test
    @DisplayName("Presents: limits, web links only, a vote names its present")
    fun `gift validation`() {
        val gift = ExtensionItemData.Gift(title = "Buch")
        assertTrue(gift.validate().isEmpty())
        assertTrue(gift.copy(priceCents = 0, link = "HTTPS://example.com/a?b=c").validate().isEmpty())
        val refused = listOf(
            gift.copy(title = " "), gift.copy(title = "x".repeat(101)), gift.copy(priceCents = -1), gift.copy(priceCents = 100_000_001),
            gift.copy(link = "javascript:alert(1)"), gift.copy(link = "https://"), gift.copy(link = "https://a b"), gift.copy(link = "https://a/" + "x".repeat(2_000)),
        )
        refused.forEach { assertEquals(1, it.validate().size, "$it") }
        assertTrue(httpMapper.readTree(httpMapper.writeValueAsString(gift as ExtensionItemData)).has("isImportant"))

        val giftId = ObjectId().toHexString()
        val vote = ExtensionItemData.GiftVote(giftId = giftId)
        assertTrue(vote.validate().isEmpty())
        listOf(vote.copy(giftId = "nope"), vote.copy(boughtAt = -1), vote.copy(paidCents = -1)).forEach { assertEquals(1, it.validate().size, "$it") }
        assertEquals(listOf(ExtensionItemData.ItemReference("giftId", giftId, ExtensionItemData.Gift::class)), vote.referencedItems())

        assertTrue(ExtensionSettings.GiftList(giftId).validate().isEmpty())
        assertEquals(2, ExtensionSettings.GiftList("nope", "eur").validate().size)
    }

    @Test
    @DisplayName("Every type names its own settings class")
    fun `settings per type`() {
        assertTrue(ChatExtensionType.SPLIT.settingsType.isInstance(ExtensionSettings.Split()))
        assertFalse(ChatExtensionType.SPLIT.settingsType.isInstance(ExtensionSettings.None))
        assertTrue(ChatExtensionType.QUOTES.settingsType.isInstance(ExtensionSettings.None))
        assertEquals(1, ChatExtensionType.SHARED_TEXT.maxItems)
    }
}
