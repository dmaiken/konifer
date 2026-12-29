package io.konifer.domain.rules

sealed class RuleEvaluationException(
    message: String,
) : RuntimeException(message)

class RuleEvaluationRefusedException : RuleEvaluationException("Rule evaluation was refused")

class InvalidRuleEvaluationResponseException : RuleEvaluationException("Invalid response from rule evaluation provider")

class RuleEvaluationUnavailableException : RuleEvaluationException("Rule evaluation provider is unavailable")

class RuleEvaluationTimeoutException : RuleEvaluationException("Rule evaluation timed out")
