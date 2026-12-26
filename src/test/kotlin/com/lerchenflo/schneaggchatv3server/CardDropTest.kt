package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrop
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrops
import com.lerchenflo.schneaggchatv3server.games.live.cards.cardDrop
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.util.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Where a card was dropped is only for the looks: nothing is refused because of it. */
class CardDropTest {

    private fun dropOf(json: String): CardDrop? = FrameFields(Json.mapper.readTree(json)).cardDrop()

    @Test
    fun `stays on the table, strange values are ignored`() {
        assertEquals(CardDrop(0.25, -1.0), dropOf("""{"dropX":0.25,"dropY":-1}"""))
        assertEquals(CardDrop(1.0, -1.0), dropOf("""{"dropX":7,"dropY":-1e300}"""))
        listOf("{}", """{"dropX":0.5}""", """{"dropX":0.5,"dropY":null}""", """{"dropX":"0","dropY":0}""", """{"dropX":[],"dropY":0}""", """{"dropX":1e999,"dropY":0}""")
            .forEach { assertNull(dropOf(it), it) }
    }

    @Test
    fun `only remembered with a messy pile`() {
        val drop = CardDrop(0.1, 0.2)
        assertNull(CardDrops<Int>(isOn = false).also { it.add(1, drop) }[1])
        val drops = CardDrops<Int>(isOn = true)
        drops.add(1, drop)
        drops.add(2, null)
        assertEquals(listOf(drop, null), listOf(drops[1], drops[2]))
        drops.clear()
        assertNull(drops[1])
    }
}
