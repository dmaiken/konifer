package io.konifer.common.http

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class RuleProvider {
    @SerialName("local")
    LOCAL,

    @SerialName("openai")
    OPEN_AI,
    ;

    companion object {
        val default = LOCAL
    }
}
