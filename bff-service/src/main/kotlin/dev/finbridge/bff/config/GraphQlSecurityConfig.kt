package dev.finbridge.bff.config

import graphql.analysis.MaxQueryComplexityInstrumentation
import graphql.analysis.MaxQueryDepthInstrumentation
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class GraphQlSecurityConfig(
    @Value("\${finbridge.graphql.max-depth:8}") private val maxQueryDepth: Int,
    @Value("\${finbridge.graphql.max-complexity:100}") private val maxQueryComplexity: Int,
) {
    init {
        require(maxQueryDepth > 0) { "finbridge.graphql.max-depth must be > 0" }
        require(maxQueryComplexity > 0) { "finbridge.graphql.max-complexity must be > 0" }
    }

    @Bean
    fun maxQueryDepthInstrumentation(): MaxQueryDepthInstrumentation =
        MaxQueryDepthInstrumentation(maxQueryDepth)

    @Bean
    fun maxQueryComplexityInstrumentation(): MaxQueryComplexityInstrumentation =
        MaxQueryComplexityInstrumentation(maxQueryComplexity)
}
