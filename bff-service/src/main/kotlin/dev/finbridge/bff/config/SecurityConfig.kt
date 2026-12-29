package dev.finbridge.bff.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.security.web.server.SecurityWebFilterChain
import java.nio.charset.StandardCharsets
import javax.crypto.spec.SecretKeySpec

@Configuration
@EnableWebFluxSecurity
@EnableReactiveMethodSecurity
class SecurityConfig(
    @Value("\${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:}") private val jwkSetUri: String,
    @Value("\${finbridge.security.jwt-hs256-secret:}") private val hs256Secret: String,
) {

    @Bean
    fun securityWebFilterChain(http: ServerHttpSecurity): SecurityWebFilterChain =
        http
            .csrf { it.disable() }
            .authorizeExchange { exchanges ->
                exchanges
                    .pathMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/v1/accounts/**").hasAuthority("SCOPE_banking:read")
                    .pathMatchers(HttpMethod.POST, "/api/v1/pix/transfers").hasAuthority("SCOPE_pix:write")
                    .pathMatchers("/graphql").authenticated()
                    .anyExchange().denyAll()
            }
            .oauth2ResourceServer { oauth2 ->
                oauth2.jwt { }
            }
            .build()

    @Bean
    fun reactiveJwtDecoder(): ReactiveJwtDecoder {
        if (jwkSetUri.isNotBlank()) {
            return NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build()
        }
        if (hs256Secret.length >= 32) {
            val key = SecretKeySpec(hs256Secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256")
            return NimbusReactiveJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build()
        }
        throw IllegalStateException(
            "Configure either spring.security.oauth2.resourceserver.jwt.jwk-set-uri or finbridge.security.jwt-hs256-secret (>= 32 chars).",
        )
    }
}
