package io.konifer.domain.rules

enum class LocalRuleModel(
    val value: String,
) {
    SIGLIP2_BASE_PATCH16_224("siglip2-base-patch16-224"),
}

sealed interface RuleModel {
    data class Local(
        val model: LocalRuleModel,
    ) : RuleModel

    data class OpenAi(
        val modelId: String,
    ) : RuleModel
}
