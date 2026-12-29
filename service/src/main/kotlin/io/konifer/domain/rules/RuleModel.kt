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

//    data class Jev(val modelId: String) : RuleModel
}
