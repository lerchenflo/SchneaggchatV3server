package com.lerchenflo.schneaggchatv3server.games.live.blackjack

import org.springframework.stereotype.Component

/**
 * NOT part of the server: only an image built with `scripts/docker-test/stacked-cards/build.sh` has this file. Every match deals the ranks
 * in the environment variable BLACKJACK_CARDS first.
 */
@Component
class StackedBlackjackCards(definition: BlackjackLiveDefinition) {
    init {
        val ranks = System.getenv("BLACKJACK_CARDS").orEmpty().split(' ').filter { it.isNotBlank() }
        require(ranks.all { it in BlackjackShoe.RANKS }) { "BLACKJACK_CARDS has unknown ranks: ${ranks - BlackjackShoe.RANKS.toSet()}" }
        definition.newShoe = { BlackjackShoe(it, stacked = ranks) }
    }
}
