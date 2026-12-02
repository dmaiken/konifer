package io.konifer.common.http

import kotlinx.serialization.Serializable

@Serializable
data class EvaluateRuleDefinitionsRequest(
    val source: AssetSourceRequest = AssetSourceRequest(),
    val definitions: List<RuleDefinitionRequest>,
)

@Serializable
data class RuleDefinitionRequest(
    val name: String,
    val prompts: List<String>,
    val threshold: Double,
)
