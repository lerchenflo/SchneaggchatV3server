package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLevelFile
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLevels
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fire & Water as a live match (docs/live-elements-frames.md). */
class LiveElementsTest {

    /** Small enough to reach everything within a second. */
    private val small = ElementsLevelFile(
        """
        name.en=Small
        name.de=Klein
        name.it=Piccolo
        target=20
        grid
        ##############
        #............#
        #...a.b.*....#
        #.1.2...F.W..#
        ###ff#ww######
        machines
        button b1 x=6 y=4
        lever h1 x=5.5 y=4 on=false
        lift l1 x=11 y=3 width=1 height=0.25 wayY=-1 speed=1 by=b1 color=0
        fan f1 x=10 y=1 width=1 height=3 by=h1 color=1
        box k1 x=9.5 y=4
        """.trimIndent(),
    )

    private val definition = ElementsLiveDefinition().apply { levelsForTeamOf = { size -> if (size == 2) List(5) { small } else emptyList() } }
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val dora = world.player("dora")
    private val watcher = world.player("watcher")

    private fun JsonNode.text(name: String): String = get(name).stringValue()
    private fun JsonNode.number(name: String): Int = get(name).intValue()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }

    private fun begin(vararg players: LivePlayer, settings: String? = null): String {
        val lobbyId = world.lobby("ELEMENTS_LIVE", *players)
        settings?.let { assertNull(players.first().send("""{"type":"setSettings","settings":$it}""")) }
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        world.pass(3_100)
        return lobbyId
    }

    private fun LivePlayer.epoch(): Int = all("game").map { it.get("payload") }.last { it.text("t") in setOf("level", "restart", "snapshot") }.let { frame ->
        (if (frame.text("t") == "snapshot") frame.get("level") else frame).number("epoch")
    }

    private fun LivePlayer.tell(t: String, fields: String = "", epoch: Int = epoch()): String? = game("""{"t":"$t","epoch":$epoch${if (fields.isEmpty()) "" else ",$fields"}}""")

    private fun LivePlayer.moveTo(x: Double, y: Double = 4.0, at: Long = world.time, box: String = "null", epoch: Int = epoch()): String? =
        tell("moves", """"at":$at,"x":$x,"y":$y,"vx":1.0,"vy":0.0,"isGrounded":true,"onLift":null,"box":$box""", epoch)

    private fun playerOf(element: String, team: Int = 0): LivePlayer {
        val hex = anna.games("level").last().get("figures").toList().single { it.text("element") == element && it.number("team") == team }.text("userId")
        return listOf(anna, ben, cleo, dora).single { it.hex == hex }
    }

    private fun finishLevel(vararg players: LivePlayer) {
        world.pass(500)
        players.forEach { assertNull(it.tell("door", """"isInside":true""")) }
        world.pass(100)
    }

    @Test
    fun `everybody gets the level as it is in its file and who is which element`() {
        begin(anna, ben)
        val level = anna.games("level").single()
        assertEquals(listOf(1, 1, 3, 20, 0), listOf("epoch", "number", "levels", "targetSeconds", "team").map { level.number(it) })
        assertEquals(small.rows, level.get("level").texts("rows"))
        assertEquals(small.machines, level.get("level").texts("machines"))
        assertEquals("Klein", level.get("level").get("name").text("de"))
        assertEquals(setOf("FIRE", "WATER"), level.get("figures").toList().map { it.text("element") }.toSet())
        assertEquals(setOf(anna.hex, ben.hex), level.get("figures").toList().map { it.text("userId") }.toSet())
        assertEquals("TOGETHER", level.text("mode"))
        assertEquals(level, watcher.games("level").single())
    }

    @Test
    fun `a place goes to everybody unless nobody could be there yet`() {
        begin(anna, ben)
        val fire = playerOf("FIRE")
        fire.moveTo(4.0)
        world.pass(100)
        val place = ben.games("moved").single().get("figures").get(0)
        assertEquals(fire.hex to 4.0, place.text("userId") to place.get("x").doubleValue())
        assertEquals(world.time - 100, place.get("at").longValue())

        fire.moveTo(12.0)
        fire.moveTo(5.0, at = world.time + 60_000)
        fire.moveTo(-3.0)
        fire.moveTo(5.0, at = world.time - 5_000)
        fire.moveTo(5.0, epoch = 7)
        world.pass(100)
        assertEquals(1, ben.games("moved").size)
        assertNull(fire.moveTo(5.0))
        world.pass(100)
        assertEquals(2, ben.games("moved").size)
        assertEquals("NOT_PLAYER", watcher.tell("moves"))
    }

    @Test
    fun `whoever walks away from the door is not in it any more`() {
        begin(anna, ben)
        val (fire, water) = playerOf("FIRE") to playerOf("WATER")
        val doorX = 8.5
        world.pass(1_000)
        assertNull(fire.moveTo(doorX))
        assertNull(fire.tell("door", """"isInside":true"""))
        world.pass(1_000)
        assertNull(fire.moveTo(2.5))
        assertNull(water.tell("door", """"isInside":true"""))
        world.pass(500)
        assertEquals(0, fire.games("levelEnd").size)
        assertNull(fire.moveTo(doorX))
        assertNull(fire.tell("door", """"isInside":true"""))
        world.pass(500)
        assertEquals(1, fire.games("levelEnd").size)
    }

    @Test
    fun `many small steps are not faster than one long one`() {
        begin(anna, ben)
        val fire = playerOf("FIRE")
        repeat(8) { fire.moveTo(3.5 + it) }
        world.pass(100)
        assertTrue(ben.games("moved").single().get("figures").get(0).get("x").doubleValue() < 6.0)
    }

    @Test
    fun `a gem goes to its own element, and only once`() {
        begin(anna, ben)
        val (fire, water) = playerOf("FIRE") to playerOf("WATER")
        world.pass(500)
        assertEquals("OUT_OF_REACH", water.tell("gem", """"id":0"""))
        assertEquals("OUT_OF_REACH", water.tell("gem", """"id":99"""))
        assertNull(fire.tell("gem", """"id":0"""))
        assertNull(fire.tell("gem", """"id":2"""))
        assertNull(water.tell("gem", """"id":2"""))
        assertEquals(listOf(0 to fire.hex, 2 to fire.hex), watcher.games("taken").map { it.number("id") to it.text("userId") })
    }

    @Test
    fun `a button works while somebody stands on it`() {
        begin(anna, ben)
        world.pass(300)
        anna.moveTo(6.5)
        assertEquals(listOf("b1"), ben.games("switches").last().texts("activeIds"))
        val up = ben.games("machine").single()
        assertEquals(listOf("l1", 0.0, 1.0, world.time), listOf(up.text("id"), up.get("from").doubleValue(), up.get("to").doubleValue(), up.get("startedAt").longValue()))
        world.pass(500)
        anna.moveTo(8.5)
        world.pass(100)
        val down = ben.games("machine").last()
        assertEquals(0.0, down.get("to").doubleValue())
        assertEquals(0.5, down.get("from").doubleValue(), 0.11)
        assertEquals(emptyList(), ben.games("switches").last().texts("activeIds"))
    }

    @Test
    fun `a lever stays as it was turned`() {
        begin(anna, ben)
        world.pass(300)
        assertNull(anna.tell("lever", """"id":"h1","at":${world.time},"isOn":true"""))
        world.pass(1_000)
        assertEquals(listOf(listOf("h1")), ben.games("switches").map { it.texts("activeIds") })
        anna.tell("lever", """"id":"h1","at":${world.time},"isOn":false""")
        assertEquals(emptyList(), ben.games("switches").last().texts("activeIds"))
        assertEquals("OUT_OF_REACH", anna.tell("lever", """"id":"h7","at":${world.time},"isOn":false"""))
    }

    @Test
    fun `a box works a button too, and only somebody beside it can push it`() {
        begin(anna, ben)
        anna.moveTo(2.6, box = """{"id":"k1","x":6.5,"y":4.0}""")
        world.pass(100)
        assertTrue(ben.games("moved").single().get("figures").get(0).get("box").isNull)
        assertEquals(0, ben.games("switches").size)
        world.pass(400)
        anna.moveTo(8.0, box = """{"id":"k1","x":6.5,"y":4.0}""")
        assertEquals(listOf("b1"), ben.games("switches").last().texts("activeIds"))
        world.pass(100)
        assertEquals("k1", ben.games("moved").last().get("figures").get(0).get("box").text("id"))
    }

    @Test
    fun `whoever dies sends the whole team back to the start`() {
        begin(anna, ben)
        val fire = playerOf("FIRE")
        world.pass(500)
        fire.tell("gem", """"id":0""")
        fire.tell("died", """"at":${world.time},"cause":"WATER"""")
        playerOf("WATER").tell("died", """"at":${world.time},"cause":"LAVA"""")
        assertEquals(0, ben.games("died").single().number("penaltyMillis"))
        world.pass(500)
        val restart = ben.games("restart").single()
        assertEquals(listOf(2, 1), listOf(restart.number("epoch"), restart.number("deaths")))
        assertEquals(world.time + 1_000, restart.get("startsAt").longValue())
        fire.tell("gem", """"id":0""", epoch = 1)
        world.pass(1_500)
        assertEquals(1, ben.games("taken").size)
        fire.tell("gem", """"id":0""")
        assertEquals(2, ben.games("taken").size)
    }

    @Test
    fun `with the other setting only this figure goes back and the clock gets five seconds more`() {
        begin(anna, ben, settings = """{"onDeath":"RESPAWN"}""")
        val fire = playerOf("FIRE")
        world.pass(500)
        fire.tell("gem", """"id":0""")
        fire.tell("died", """"at":${world.time},"cause":"WATER"""")
        fire.tell("died", """"at":${world.time},"cause":"WATER"""")
        assertEquals(5_000, ben.games("died").single().number("penaltyMillis"))
        world.pass(1_000)
        assertNull(fire.moveTo(2.6))
        world.pass(100)
        assertEquals(0, ben.games("restart").size)
        ben.disconnect()
        ben.connect()
        assertEquals(5_000, ben.games("snapshot").single().get("level").number("penaltyMillis"))
        finishLevel(anna, ben)
        val end = anna.games("levelEnd").single()
        assertEquals(1, end.number("gems"))
        assertTrue(end.number("millis") in 7_100..7_600, "${end.number("millis")}")
    }

    @Test
    fun `whoever went back alone is seen at the start at once, whatever the phone still tells from before`() {
        begin(anna, ben, settings = """{"onDeath":"RESPAWN"}""")
        val fire = playerOf("FIRE")
        world.pass(700)
        fire.moveTo(11.0)
        world.pass(100)
        val diedAt = world.time
        fire.tell("died", """"at":$diedAt,"cause":"WATER"""")
        world.pass(500)
        fire.moveTo(11.0)
        fire.moveTo(11.0, at = diedAt + 999)
        world.pass(500)
        fire.moveTo(2.5, at = diedAt + 1_000)
        world.pass(100)
        assertEquals(listOf(11.0, 2.5), ben.games("moved").map { it.get("figures").get(0).get("x").doubleValue() })
    }

    @Test
    fun `a journey ends with stars for every level and everybody wins`() {
        begin(anna, ben)
        val (fire, water) = playerOf("FIRE") to playerOf("WATER")
        world.pass(500)
        fire.tell("gem", """"id":0""")
        water.tell("gem", """"id":1""")
        water.tell("gem", """"id":2""")
        finishLevel(anna, ben)
        val end = anna.games("levelEnd").single()
        assertEquals(listOf(3, 3), listOf(end.number("stars"), end.number("gems")))
        assertEquals(world.time + 5_000, end.get("nextAt").longValue())
        world.pass(5_100)
        assertEquals(2, anna.games("level").last().number("number"))
        world.pass(3_100)
        finishLevel(anna, ben)
        assertEquals(2, anna.games("levelEnd").last().number("stars"))
        world.pass(8_200)
        world.pass(25_000)
        finishLevel(anna, ben)
        assertEquals(1, anna.games("levelEnd").last().number("stars"))
        assertTrue(anna.games("levelEnd").last().get("nextAt").isNull)
        world.pass(3_100)
        val matchEnd = anna.games("matchEnd").single()
        assertEquals(setOf(anna.hex, ben.hex), matchEnd.texts("winnerIds").toSet())
        assertEquals(listOf(3, 2, 1), matchEnd.get("levels").toList().map { it.number("stars") })
        assertEquals(listOf(3, 6), matchEnd.get("teams").toList().single().let { listOf(it.number("levels"), it.number("stars")) })
        assertEquals("ENDED", anna.phase)
    }

    @Test
    fun `whoever is gone becomes a stone that nobody has to wait for`() {
        begin(anna, ben)
        val fire = playerOf("FIRE")
        val other = listOf(anna, ben).single { it !== fire }
        other.disconnect()
        fire.tell("door", """"isInside":true""")
        world.pass(19_000)
        assertEquals(0, fire.games("levelEnd").size)
        fire.tell("gem", """"id":0""")
        fire.tell("gem", """"id":2""")
        world.pass(1_100)
        assertEquals(listOf(other.hex), fire.games("stones").last().texts("userIds"))
        // The water's gem is not missed, only the time is over
        assertEquals(2, fire.games("levelEnd").single().number("stars"))
        other.connect()
        world.pass(100)
        assertEquals(emptyList(), fire.games("stones").last().texts("userIds"))
        assertNotNull(other.games("snapshot").single().get("levelEnd").takeUnless { it.isNull })
    }

    @Test
    fun `everybody together can give up, and nobody wins`() {
        begin(anna, ben)
        anna.tell("giveUp", """"isWanted":true""")
        assertEquals(listOf(anna.hex), ben.games("wishes").single().texts("giveUp"))
        anna.tell("giveUp", """"isWanted":false""")
        ben.tell("giveUp", """"isWanted":true""")
        world.pass(200)
        assertEquals("RUNNING", anna.phase)
        anna.tell("giveUp", """"isWanted":true""")
        world.pass(200)
        assertEquals(emptyList(), anna.games("matchEnd").single().texts("winnerIds"))
    }

    @Test
    fun `without a teammate a level can be skipped`() {
        begin(anna, ben)
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        anna.tell("giveUp", """"isWanted":true""")
        world.pass(100)
        assertEquals(0, anna.games("levelEnd").single().number("stars"))
        world.pass(5_100)
        assertEquals(2, anna.games("level").last().number("number"))
        assertEquals("RUNNING", anna.phase)
    }

    @Test
    fun `everybody together can start the level again`() {
        begin(anna, ben)
        anna.tell("again", """"isWanted":true""")
        world.pass(200)
        assertEquals(0, ben.games("restart").size)
        ben.tell("again", """"isWanted":true""")
        world.pass(100)
        assertEquals(listOf(2, 0), ben.games("restart").single().let { listOf(it.number("epoch"), it.number("deaths")) })
        world.pass(3_000)
        assertEquals(1, ben.games("restart").size)
    }

    @Test
    fun `a short loss of the connection decides nothing, a long one lets the wish of the others through`() {
        for ((wish, frame) in listOf("again" to "restart", "giveUp" to "levelEnd")) {
            begin(anna, ben)
            ben.disconnect()
            anna.tell(wish, """"isWanted":true""")
            world.pass(14_800)
            assertEquals(0, anna.games(frame).size, wish)
            world.pass(300)
            assertEquals(1, anna.games(frame).size, wish)
            assertEquals("RUNNING", anna.phase)
            ben.connect()
            listOf(ben, watcher, anna).forEach { it.send("""{"type":"leaveLobby"}""") }
        }
    }

    @Test
    fun `a level that takes longer than ten minutes ends the match`() {
        begin(anna, ben)
        repeat(9) {
            world.pass(60_000)
            anna.tell("again", """"isWanted":true""")
            ben.tell("again", """"isWanted":true""")
        }
        assertEquals("RUNNING", anna.phase)
        world.pass(61_000)
        assertEquals(emptyList(), anna.games("matchEnd").single().texts("winnerIds"))
    }

    @Test
    fun `who comes back sees everything as it is`() {
        begin(anna, ben)
        val (fire, water) = playerOf("FIRE") to playerOf("WATER")
        world.pass(500)
        fire.tell("gem", """"id":0""")
        fire.moveTo(6.5)
        water.moveTo(8.0, box = """{"id":"k1","x":8.8,"y":4.0}""")
        water.tell("giveUp", """"isWanted":true""")
        fire.disconnect()
        world.pass(300)
        fire.connect()
        val snapshot = fire.games("snapshot").single()
        assertEquals("l1", snapshot.get("machines").toList().single().text("id"))
        assertEquals(listOf("b1"), snapshot.texts("activeIds"))
        assertEquals(0 to fire.hex, snapshot.get("taken").toList().single().let { it.number("id") to it.text("userId") })
        assertEquals(8.8, snapshot.get("boxes").toList().single().get("x").doubleValue())
        assertEquals(mapOf(fire.hex to 6.5, water.hex to 8.0), snapshot.get("figures").toList().associate { it.text("userId") to it.get("x").doubleValue() })
        assertEquals(listOf(water.hex), snapshot.texts("giveUp"))
        assertEquals(1, snapshot.get("level").number("epoch"))
    }

    @Test
    fun `a viewer plays on for somebody who is gone`() {
        begin(anna, ben)
        assertEquals("NOT_ALLOWED", watcher.send("""{"type":"joinMatch","join":true}"""))
        val element = anna.games("level").single().get("figures").toList().single { it.text("userId") == ben.hex }.text("element")
        ben.tell("giveUp", """"isWanted":true""")
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(200)
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(100)
        val figures = anna.games("snapshot").last().get("level").get("figures").toList()
        assertEquals(element, figures.single { it.text("userId") == watcher.hex }.text("element"))
        assertEquals(emptyList(), anna.games("snapshot").last().texts("stoneIds"))
        assertEquals(emptyList(), anna.games("snapshot").last().texts("giveUp"))
        finishLevel(anna, watcher)
        assertEquals(1, anna.games("levelEnd").size)
    }

    // ── Race ──

    private fun beginRace(): Pair<List<LivePlayer>, List<LivePlayer>> {
        begin(anna, ben, cleo, dora, settings = """{"mode":"RACE"}""")
        return listOf(anna, ben, cleo, dora).partition { it.games("level").single().number("team") == 0 }
    }

    @Test
    fun `the first team through all levels wins the race`() {
        val (first, second) = beginRace()
        assertEquals(2 to 2, first.size to second.size)
        assertEquals(4, anna.games("level").single().get("figures").size())
        finishLevel(*second.toTypedArray())
        assertEquals(0, first.first().games("levelEnd").size)
        assertEquals(listOf(0 to 0, 1 to 1), first.first().games("progress").single().get("teams").toList().map { it.number("team") to it.number("number") })
        repeat(2) {
            world.pass(8_200)
            finishLevel(*second.toTypedArray())
        }
        world.pass(3_100)
        val matchEnd = anna.games("matchEnd").single()
        assertEquals(second.map { it.hex }.toSet(), matchEnd.texts("winnerIds").toSet())
        assertEquals(listOf(0, 3), matchEnd.get("teams").toList().map { it.number("levels") })
        assertEquals(3, matchEnd.get("levels").size())
    }

    @Test
    fun `when both teams are through at the same moment, the stars decide`() {
        val (first, second) = beginRace()
        world.pass(500)
        assertNull(playerOf("FIRE", team = 1).tell("gem", """"id":0"""))
        assertNull(playerOf("WATER", team = 1).tell("gem", """"id":1"""))
        assertNull(playerOf("WATER", team = 1).tell("gem", """"id":2"""))
        finishLevel(*(first + second).toTypedArray())
        repeat(2) {
            world.pass(8_200)
            finishLevel(*(first + second).toTypedArray())
        }
        world.pass(3_100)
        val matchEnd = anna.games("matchEnd").single()
        assertEquals(listOf(3, 3), matchEnd.get("teams").toList().map { it.number("levels") })
        assertEquals(second.map { it.hex }.toSet(), matchEnd.texts("winnerIds").toSet())
    }

    @Test
    fun `a start of one team is nothing to the other, but everybody sees where all are`() {
        val (first, second) = beginRace()
        first.first().tell("died", """"at":${world.time},"cause":"SLIME"""")
        world.pass(600)
        assertEquals(1, first.last().games("restart").size)
        assertEquals(0, second.first().games("restart").size + second.first().games("died").size)
        second.first().moveTo(3.0)
        world.pass(100)
        assertEquals(listOf(1, 1, 1), first.first().games("moved").single().let { listOf(it.number("team"), it.number("epoch"), it.number("number")) })
    }

    @Test
    fun `nobody gets ahead in the race by skipping`() {
        val (first, second) = beginRace()
        first.last().send("""{"type":"leaveLobby"}""")
        world.pass(100)
        first.first().tell("giveUp", """"isWanted":true""")
        world.pass(500)
        assertEquals(0, first.first().games("levelEnd").size)
        finishLevel(*second.toTypedArray())
        world.pass(100)
        assertEquals(0, first.first().games("levelEnd").single().number("stars"))
    }

    @Test
    fun `a team that gives up loses the race`() {
        val (first, second) = beginRace()
        first.forEach { it.tell("giveUp", """"isWanted":true""") }
        world.pass(200)
        assertEquals(second.map { it.hex }.toSet(), anna.games("matchEnd").single().texts("winnerIds").toSet())
    }

    @Test
    fun `both teams of a race need the same size`() {
        val lobbyId = world.lobby("ELEMENTS_LIVE", anna, ben)
        anna.send("""{"type":"setSettings","settings":{"mode":"RACE"}}""")
        listOf(cleo, dora).forEach { it.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""") }
        val players = listOf(anna, ben, cleo, dora)
        players.take(3).forEach { it.send("""{"type":"setTeam","team":1}""") }
        players.forEach { it.send("""{"type":"setReady","ready":true}""") }
        assertEquals("TOO_MANY_PLAYERS", anna.send("""{"type":"start"}"""))
        cleo.send("""{"type":"setTeam","team":null}""")
        cleo.send("""{"type":"setReady","ready":true}""")
        assertNull(anna.send("""{"type":"start"}"""))
        world.pass(3_000)
        assertEquals(listOf(1, 1, 0, 0), players.map { it.games("level").single().number("team") })
    }

    @Test
    fun `there are only seats for teams with levels`() {
        val together = definition.defaults()
        assertEquals(2, definition.seatLimit(together))
        assertEquals(4, definition.seatLimit(together + ("mode" to "RACE")))
        definition.levelsForTeamOf = { size -> if (size == 3) emptyList() else listOf(small) }
        assertEquals(8, definition.seatLimit(together + ("mode" to "RACE")))
        val lobbyId = world.lobby("ELEMENTS_LIVE", anna, ben, cleo)
        listOf(anna, ben, cleo).forEach { it.send("""{"type":"setReady","ready":true}""") }
        assertEquals("BAD_SETTINGS", anna.send("""{"type":"start"}"""), lobbyId)
    }

    // ── Whole levels ──

    private class Playthrough(val stars: List<Int>, val deaths: List<JsonNode>, val refusals: List<String>, val ending: String)

    /** A team plays the proofs of these levels until somebody dies. News of the server arrive up to 100 ms late, on slow phones 100 to 200 ms. */
    private fun play(teamSize: Int, numbers: List<Int>, areSlow: Boolean): Playthrough {
        definition.levelsForTeamOf = { size -> if (size == teamSize) numbers.map { ElementsLevels.forTeamOf(teamSize)[it - 1] } else emptyList() }
        val proofs = numbers.map { ElementsProof.of("${FILE_NAMES.getValue(teamSize)}-${it.toString().padStart(2, '0')}") }
        val team = List(teamSize) { world.player("player$it") }
        val viewer = world.player("viewer")
        val lobbyId = world.lobby("ELEMENTS_LIVE", *team.toTypedArray())
        assertNull(team.first().send("""{"type":"setSettings","settings":{"levels":"10"}}"""))
        viewer.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        val phones = team.map { player -> ElementsPhone(player, areSlow) { number, element, step -> proofs[number - 1].inputAt(element, step) } }
        world.start(*team.toTypedArray())
        var rounds = 0
        while (viewer.phase == "RUNNING" && viewer.games("died").isEmpty() && rounds++ < numbers.size * 1_200) {
            phones.forEach { it.readFrames() }
            do { val moved = phones.map { it.stepUntil(world.time) } } while (moved.any { it })
            world.pass(100)
        }
        return Playthrough(viewer.games("levelEnd").map { it.number("stars") }, viewer.games("died"), phones.flatMap { it.refusals }, phones.joinToString { it.whereItEnded } + " | differences: " + phones.mapNotNull { it.firstDifference(proofs.last()) }.sortedBy { it.first }.joinToString { it.second })
            .also { (team + viewer).forEach { player -> player.send("""{"type":"leaveLobby"}""") } }
    }

    private fun levelNumbers(teamSize: Int): List<Int> = ElementsLevels.forTeamOf(teamSize).indices.map { it + 1 }

    private val playedTeamSizes = FILE_NAMES.keys.filter { ElementsLevels.forTeamOf(it).isNotEmpty() }

    private fun playAlone(areSlow: Boolean): Map<String, Playthrough> = playedTeamSizes.flatMap { teamSize ->
        levelNumbers(teamSize).map { "${FILE_NAMES[teamSize]}-$it" to play(teamSize, listOf(it), areSlow) }
    }.toMap().onEach { (name, level) -> println("ELEMENTS ${if (areSlow) "slow" else "normal"} $name: ${level.stars}${if (level.stars == listOf(3)) "" else " " + level.ending}") }

    @Test
    fun `two phones finish all levels in one match with all stars`() {
        val journey = play(2, levelNumbers(2), areSlow = false)
        assertEquals(levelNumbers(2).map { 3 }, journey.stars, "deaths ${journey.deaths}")
        assertEquals(emptyList(), journey.deaths)
        assertEquals(emptyList(), journey.refusals)
    }

    @Test
    fun `phones finish every level with all stars`() {
        val levels = playAlone(areSlow = false)
        assertEquals(emptyMap(), levels.filterValues { it.refusals.isNotEmpty() }.mapValues { it.value.refusals })
        assertEquals(emptyMap(), levels.filterValues { it.stars != listOf(3) }.mapValues { it.value.ending })
    }

    @Test
    fun `slow phones are never refused`() {
        assertEquals(emptyMap(), playAlone(areSlow = true).filterValues { it.refusals.isNotEmpty() }.mapValues { it.value.refusals })
    }

    @Test
    fun `odd frames never end the match`() {
        val places = arrayOf<Pair<String, (JsonNode) -> List<Any?>>>(
            "epoch" to { _ -> listOf(anna.epoch()) },
            "at" to { _ -> listOf(world.time, world.time - 50) },
        )
        world.surviveHostileInput(
            "ELEMENTS_LIVE", listOf(anna, ben), watcher, "level", """{"onDeath":"RESPAWN"}""",
            HostileFrame(
                "moves", *places,
                "x" to { _ -> listOf(2.5, 3.0, 4.0) }, "y" to { _ -> listOf(4.0, 3.5) }, "vx" to { _ -> listOf(0, 7.0) }, "vy" to { _ -> listOf(0, -14.8) },
                "isGrounded" to { _ -> listOf(true, false) }, "onLift" to { _ -> listOf(null, "\"l1\"") }, "box" to { _ -> listOf(null, """{"id":"k1","x":9.0,"y":4.0}""") },
            ),
            HostileFrame("gem", *places, "id" to { _ -> listOf(0, 1, 2) }),
            HostileFrame("lever", *places, "id" to { _ -> listOf("\"h1\"") }, "isOn" to { _ -> listOf(true, false) }),
            HostileFrame("died", *places, "cause" to { _ -> listOf("\"LAVA\"", "\"SLIME\"") }),
            HostileFrame("door", *places, "isInside" to { _ -> listOf(true, false) }),
            HostileFrame("again", *places, "isWanted" to { _ -> listOf(true, false) }),
            HostileFrame("giveUp", *places, "isWanted" to { _ -> listOf(false) }),
        )
    }

    private companion object {
        val FILE_NAMES = mapOf(2 to "two", 3 to "three", 4 to "four")
    }
}
