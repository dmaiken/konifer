package io.konifer

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class DecisionsContractTest {
    @Test
    fun `requires questions in the Decisions request`() {
        val request =
            DecisionsContract.request(
                """{"model":"test-model","input":"test input"}""",
                "application/json",
                "Bearer test-key",
            )
        val report = DecisionsContract.validateRequest(request)
        report.hasErrors() shouldBe true
        report.messages.joinToString() shouldContain "questions"
    }

    @Test
    fun `rejects a message with an unsupported role`() {
        fun request(role: String) =
            DecisionsContract.request(
                """
                {
                  "model":"test-model",
                  "input":[{"type":"message","role":"$role","content":[{"type":"input_text","text":"test input"}]}],
                  "questions":[{"type":"predicate","name":"tree","instructions":"Is there a tree?"}]
                }
                """.trimIndent(),
                "application/json",
                "Bearer test-key",
            )
        DecisionsContract.validateRequest(request("user")).hasErrors() shouldBe false
        DecisionsContract.validateRequest(request("unknown")).hasErrors() shouldBe true
    }

    @Test
    fun `requires usage in a successful Decisions response`() {
        val report = DecisionsContract.validateResponse(200, """{"model":"test-model","answers":[]}""", "application/json")
        report.hasErrors() shouldBe true
        report.messages.joinToString() shouldContain "usage"
    }

    @Test
    fun `accepts a response with predicate and refusal answers`() {
        val body =
            DecisionsStub.successBody(
                "test-model",
                """[{"type":"predicate","name":"tree","probability":0.9},{"type":"refusal","name":"other"}]""",
            )
        val report = DecisionsContract.validateResponse(200, body, "application/json")
        report.messages shouldBe emptyList()
    }
}
