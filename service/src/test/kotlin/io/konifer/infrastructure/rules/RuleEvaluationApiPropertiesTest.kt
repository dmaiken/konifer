package io.konifer.infrastructure.rules

import com.typesafe.config.ConfigFactory
import io.konifer.common.http.RuleProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.server.config.ApplicationConfigurationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class RuleEvaluationApiPropertiesTest {
    @Test
    fun `the API defaults to disabled and enabling it only permits local rules`() {
        ConfigFactory.empty().getRuleEvaluationApiProperties().enabled shouldBe false
        properties("enabled = true").enabledProviders shouldBe setOf(RuleProvider.LOCAL)
        properties("providers = [local, openai]").enabledProviders shouldBe emptySet()
        properties("enabled = false, providers = []").enabledProviders shouldBe emptySet()
    }

    @Test
    fun `explicit providers replace defaults and ignore duplicates`() {
        properties("enabled = true, providers = [openai, openai]").enabledProviders shouldBe setOf(RuleProvider.OPEN_AI)
        properties("enabled = true, providers = [local, openai]").enabledProviders shouldBe RuleProvider.entries.toSet()
    }

    @ParameterizedTest
    @ValueSource(strings = ["[]", "[unknown]", "[local, unknown]", "openai", "null", "[null]", "{}"])
    fun `invalid provider lists fail configuration`(providers: String) {
        shouldThrow<ApplicationConfigurationException> { properties("enabled = true, providers = $providers") }
    }

    private fun properties(config: String) = ConfigFactory.parseString("api.rule-evaluation { $config }").getRuleEvaluationApiProperties()
}
