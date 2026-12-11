package com.lerchenflo.schneaggchatv3server.core.security

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitFilter
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.provisioning.InMemoryUserDetailsManager
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

@Configuration
@EnableWebSecurity
class SecurityConfig(
    private val jwtAuthFilter: JwtAuthFilter,
    private val rateLimitFilter: RateLimitFilter,
    private val unauthenticatedEntryPoint: UnauthenticatedEntryPoint,
) {

    //Create empty default user for ignoring error message
    @Bean
    fun userDetailsService(): UserDetailsService =
        InMemoryUserDetailsManager()

    @Bean
    fun filterChain(httpSecurity: HttpSecurity): SecurityFilterChain {
        return httpSecurity
            .csrf { csrf -> csrf.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .headers { headers -> headers.addHeaderWriter(::writeWebsiteContentSecurityPolicy) }
            .authorizeHttpRequests { auth ->
                auth
                    //Allow auth endpoint (Login Register token refresh)
                    .requestMatchers("/auth/**")
                    .permitAll()
                    //Public endpoint for common stuff (Ping etc)
                    .requestMatchers("/public/test")
                    .permitAll()



                    /* Website (Auto served from static resources) */
                    //Allow index
                    .requestMatchers("/")
                    .permitAll()

                    //Privacy policy
                    .requestMatchers("/privacypolicy.html")
                    .permitAll()

                    //Impressum (Offenlegung nach MedienG)
                    .requestMatchers("/impressum.html")
                    .permitAll()

                    //Account löschen
                    .requestMatchers("/delete_account.html")
                    .permitAll()

                    //Passwort zurücksetzen
                    .requestMatchers("/reset_password.html")
                    .permitAll()

                    .requestMatchers("/reset_password_form.html")
                    .permitAll()

                    .requestMatchers("/stats.html")
                    .permitAll()

                    .requestMatchers("/donations.html")
                    .permitAll()

                    //FAQ
                    .requestMatchers("/faq.html")
                    .permitAll()

                    //Admin panel shell (ChefdevPageController, script inlined) - the HTML carries no
                    //data, everything is fetched afterwards via /chefdev/api/** which stays
                    //authenticated + role-gated. A browser navigation cannot carry an Authorization
                    //header, so the shell itself must be public.
                    .requestMatchers("/chefdev.html")
                    .permitAll()

                    //Public donation totals for the donations page
                    .requestMatchers("/public/donations")
                    .permitAll()

                    //Public FAQ entries for the FAQ page
                    .requestMatchers("/public/faq")
                    .permitAll()
                    //Contributor numbers from GitHub for the statistics page
                    .requestMatchers("/public/contributors")
                    .permitAll()
                    //Server version for the website footer
                    .requestMatchers("/public/version")
                    .permitAll()

                    //Favicon
                    .requestMatchers("/favicon.ico")
                    .permitAll()
                    //Style
                    .requestMatchers("/css/**")
                    .permitAll()
                    //Javascript
                    .requestMatchers("/js/**")
                    .permitAll()
                    //Fonts and icons
                    .requestMatchers("/fonts/**")
                    .permitAll()
                    //images
                    .requestMatchers("/web_images/**")
                    .permitAll()

                    //Translation strings (xml)
                    .requestMatchers("/i18n/**")
                    .permitAll()

                    //Search engines
                    .requestMatchers("/robots.txt", "/sitemap.xml")
                    .permitAll()



                    //Allow forward of all Errors.
                    //ASYNC is the container re-dispatching a request the app answered
                    //asynchronously (the admin SSE stream) once that response ends. It carries no
                    //SecurityContext - JwtAuthFilter is a OncePerRequestFilter and does not run on
                    //async dispatches - so authorizing it again would deny a request that was
                    //already authorized on its initial dispatch, and the denial can't even be
                    //written because the streamed body is long since committed.
                    .dispatcherTypeMatchers(
                        DispatcherType.ERROR,
                        DispatcherType.FORWARD,
                        DispatcherType.ASYNC
                    )
                    .permitAll()

                    //Any other request needs to be authenticated
                    .anyRequest()
                    .authenticated()
            }

            //Default error is unauthorized (401), missing website pages get 404 (see UnauthenticatedEntryPoint)
            .exceptionHandling { configurer ->
                configurer
                    .authenticationEntryPoint(unauthenticatedEntryPoint)
            }
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter::class.java)
            .addFilterAfter(rateLimitFilter, JwtAuthFilter::class.java)
            .build()
    }

    /**
     * Second line against XSS on every HTML page: only script files of this server run, no inline
     * script, so page scripts belong in `static/js`. Other responses (API, media) don't need it, and
     * the admin page has its own stricter policy (ChefdevPageController).
     */
    private fun writeWebsiteContentSecurityPolicy(request: HttpServletRequest, response: HttpServletResponse) {
        if (response.contentType?.startsWith("text/html") != true || response.containsHeader(CSP_HEADER)) return

        // The statistics page shows the contributor pictures as data addresses (ContributorService)
        val isStats = request.requestURI == "/stats.html"
        val policy = listOf(
            "default-src 'none'",
            "script-src 'self'",
            "style-src 'self' 'unsafe-inline'",
            "font-src 'self'",
            "img-src 'self'" + if (isStats) " data:" else "",
            "connect-src 'self'",
            "base-uri 'none'",
            "form-action 'self'",
            "frame-ancestors 'none'",
        )
        response.setHeader(CSP_HEADER, policy.joinToString("; "))
    }

    private companion object {
        const val CSP_HEADER = "Content-Security-Policy"
    }
}
