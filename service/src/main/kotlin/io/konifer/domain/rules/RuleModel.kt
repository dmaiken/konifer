package io.konifer.domain.rules

object LocalRuleModels {
    const val SIGLIP2_BASE_PATCH16_224 = "siglip2-base-patch16-224"
}

enum class LocalRuleModel(
    val value: String,
) {
    SIGLIP2_BASE_PATCH16_224(LocalRuleModels.SIGLIP2_BASE_PATCH16_224),
}

fun String.toLocalRuleModel(): LocalRuleModel =
    when (this) {
        LocalRuleModels.SIGLIP2_BASE_PATCH16_224 -> LocalRuleModel.SIGLIP2_BASE_PATCH16_224
        else -> throw IllegalArgumentException("Invalid rule 'model': $this")
    }

sealed interface RuleModel {
    data class Local(
        val model: LocalRuleModel,
    ) : RuleModel

    data class OpenAi(
        val modelId: String,
    ) : RuleModel

    /**
     * Placeholder if not specified. We will try to deduce the model configuration based on what is enabled.
     * If rule definitions activate more than one model, this will throw when used.
     */
    data object Unspecified : RuleModel
//    data class Jev(val modelId: String) : RuleModel
}
