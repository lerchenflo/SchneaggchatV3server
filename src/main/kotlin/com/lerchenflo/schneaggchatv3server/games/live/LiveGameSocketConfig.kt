package com.lerchenflo.schneaggchatv3server.games.live

import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

/** Registers next to the chat socket's config, which enables WebSockets for the whole server. */
@Configuration
class LiveGameSocketConfig(private val handler: LiveGameSocketHandler) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(handler, "/gamews")
    }
}
