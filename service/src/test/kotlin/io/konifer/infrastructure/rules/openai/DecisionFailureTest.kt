package io.konifer.infrastructure.rules.openai

import com.openai.errors.OpenAIInvalidDataException
import com.openai.errors.OpenAIIoException
import io.konifer.domain.rules.InvalidRuleEvaluationResponseException
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleEvaluationUnavailableException
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException

class DecisionFailureTest {
    @Test
    fun `classifies upstream HTTP errors independently of local validation`() {
        for (status in listOf(400, 404, 422, 409, 302)) {
            failureForStatus(status).shouldBeInstanceOf<InvalidRuleEvaluationResponseException>()
        }
        for (status in listOf(401, 403, 429, 500, 502, 503, 599)) {
            failureForStatus(status).shouldBeInstanceOf<RuleEvaluationUnavailableException>()
        }
        for (status in listOf(408, 504)) {
            failureForStatus(status).shouldBeInstanceOf<RuleEvaluationTimeoutException>()
        }
    }

    @Test
    fun `distinguishes transport errors from timeouts and response decoding failures`() {
        OpenAIIoException(cause = ConnectException()).toRuleEvaluationException().shouldBeInstanceOf<RuleEvaluationUnavailableException>()
        OpenAIInvalidDataException().toRuleEvaluationException().shouldBeInstanceOf<InvalidRuleEvaluationResponseException>()
        for (timeout in listOf(SocketTimeoutException(), InterruptedIOException("timeout"))) {
            OpenAIIoException(cause = timeout).toRuleEvaluationException().shouldBeInstanceOf<RuleEvaluationTimeoutException>()
            OpenAIInvalidDataException(cause = RuntimeException(timeout))
                .toRuleEvaluationException()
                .shouldBeInstanceOf<RuleEvaluationTimeoutException>()
        }
    }
}
