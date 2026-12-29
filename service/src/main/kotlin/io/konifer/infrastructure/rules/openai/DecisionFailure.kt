package io.konifer.infrastructure.rules.openai

import com.openai.errors.OpenAIException
import com.openai.errors.OpenAIInvalidDataException
import com.openai.errors.OpenAIIoException
import com.openai.errors.OpenAIRetryableException
import com.openai.errors.OpenAIServiceException
import io.konifer.domain.rules.InvalidRuleEvaluationResponseException
import io.konifer.domain.rules.RuleEvaluationException
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleEvaluationUnavailableException
import java.io.InterruptedIOException
import java.util.concurrent.TimeoutException

internal fun OpenAIException.toRuleEvaluationException(): RuleEvaluationException =
    when (this) {
        is OpenAIServiceException -> {
            failureForStatus(statusCode())
        }

        is OpenAIIoException, is OpenAIInvalidDataException, is OpenAIRetryableException -> {
            val timedOut = generateSequence(cause) { it.cause }.any { it is InterruptedIOException || it is TimeoutException }
            when {
                timedOut -> RuleEvaluationTimeoutException()
                this is OpenAIInvalidDataException -> InvalidRuleEvaluationResponseException()
                else -> RuleEvaluationUnavailableException()
            }
        }

        else -> {
            throw this
        }
    }

internal fun failureForStatus(status: Int): RuleEvaluationException =
    when (status) {
        408, 504 -> RuleEvaluationTimeoutException()
        401, 403, 429, in 500..599 -> RuleEvaluationUnavailableException()
        else -> InvalidRuleEvaluationResponseException()
    }
