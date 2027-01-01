package io.konifer

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.Request
import com.atlassian.oai.validator.model.SimpleRequest
import com.atlassian.oai.validator.model.SimpleResponse
import com.atlassian.oai.validator.report.ValidationReport
import io.swagger.parser.OpenAPIParser
import io.swagger.v3.parser.core.models.ParseOptions

internal object DecisionsContract {
    const val PATH = "/v1/decisions"
    private val validator by lazy {
        val spec = checkNotNull(javaClass.getResource("/openai/openapi.json"))
        // Keep local references intact. Eager expansion walks the entire API and duplicates schemas.
        val parsed = OpenAPIParser().readLocation(spec.toExternalForm(), emptyList(), ParseOptions())
        val warnings =
            parsed.messages.filterNot {
                // Swagger Parser reports OpenAI's published x-oai-* annotations as reserved extensions.
                ".x-oai-" in it && it.endsWith(" is reserved by The OpenAPI Initiative")
            }
        check(warnings.isEmpty()) { warnings.joinToString("\n") }
        val api = checkNotNull(parsed.openAPI) { "Could not parse the vendored OpenAI specification" }
        // The validator cannot combine the "type" and "role" discriminator hints on one item.
        // The oneOf branches enforce both fields through their const constraints.
        val schemas = api.components.schemas
        schemas
            .getValue("DecisionInput")
            .oneOf
            .single { it.items != null }
            .items.discriminator = null
        schemas.getValue("DecisionInputMessage").discriminator = null
        OpenApiInteractionValidator
            .createFor(api)
            .withBasePathOverride("/v1")
            .build()
    }

    fun validateRequest(request: Request): ValidationReport = validator.validateRequest(request)

    fun validateResponse(
        status: Int,
        body: String,
        contentType: String,
    ): ValidationReport =
        validator.validateResponse(
            PATH,
            Request.Method.POST,
            SimpleResponse.Builder
                .status(status)
                .withContentType(contentType)
                .withBody(body)
                .build(),
        )

    fun request(
        body: String,
        contentType: String,
        authorization: String,
    ): Request =
        SimpleRequest.Builder
            .post(PATH)
            .withContentType(contentType)
            .withAuthorization(authorization)
            .withBody(body)
            .build()
}
