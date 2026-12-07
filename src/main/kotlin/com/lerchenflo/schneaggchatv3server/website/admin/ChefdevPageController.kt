package com.lerchenflo.schneaggchatv3server.website.admin

import org.springframework.core.io.ClassPathResource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.security.MessageDigest
import java.util.Base64

/**
 * Serves the admin panel. Page and script live in `resources/chefdev/`, outside `static/`, so the
 * public site never ships them: the script is inlined into this one response and has no URL of its
 * own. The page carries no data (everything comes from the authenticated `/chefdev/api`), so it
 * stays public in `SecurityConfig`, because a browser navigation cannot send the token.
 */
@RestController
class ChefdevPageController {

    // Read on the first request, so a broken file only breaks the admin panel, not the startup.
    private val page: String by lazy {
        val html = read("chefdev/chefdev.html")
        check(SCRIPT_MARKER in html) { "chefdev.html has no $SCRIPT_MARKER to inline the script into" }
        html.replace(SCRIPT_MARKER, "<script>$script</script>")
    }

    private val script: String by lazy { "\n${read("chefdev/chefdev.js")}\n" }

    /**
     * Second line against XSS: only the inlined admin script runs (by its hash), no other inline or
     * injected script, no plugins, no framing, data only from this server. Styles and fonts as the
     * page loads them (Font Awesome, Google Fonts).
     */
    private val contentSecurityPolicy: String by lazy {
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray(Charsets.UTF_8)))
        listOf(
            "default-src 'none'",
            "script-src 'sha256-$hash'",
            "style-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com https://fonts.googleapis.com",
            "font-src https://cdnjs.cloudflare.com https://fonts.gstatic.com",
            "img-src 'self' data:",
            "connect-src 'self'",
            "base-uri 'none'",
            "form-action 'none'",
            "frame-ancestors 'none'",
        ).joinToString("; ")
    }

    @GetMapping("/chefdev.html")
    fun page(): ResponseEntity<String> = ResponseEntity.ok()
        .contentType(MediaType("text", "html", Charsets.UTF_8))
        .cacheControl(CacheControl.noStore())
        .header("X-Robots-Tag", "noindex, nofollow")
        .header("Content-Security-Policy", contentSecurityPolicy)
        .body(page)

    private fun read(path: String): String =
        ClassPathResource(path).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        const val SCRIPT_MARKER = """<script data-inline="chefdev.js"></script>"""
    }
}
