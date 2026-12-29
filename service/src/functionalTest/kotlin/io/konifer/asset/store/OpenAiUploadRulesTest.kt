package io.konifer.asset.store

import io.konifer.BaseFunctionalTest
import io.konifer.DecisionsStub
import io.konifer.DecisionsStub.Reply
import io.konifer.ImageFactory
import io.konifer.KoniferTestScope
import io.konifer.common.http.AssetSourceRequest
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.HttpSource
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.common.http.StoreAssetRequest
import io.konifer.common.image.ImageFormat
import io.konifer.infrastructure.asset.ExternalSourceResolver
import io.konifer.infrastructure.rules.evaluate.RuleDefinitionEvaluationService
import io.konifer.infrastructure.rules.inference.Siglip2ModelFiles
import io.konifer.infrastructure.rules.openai.DecisionsClient
import io.konifer.infrastructure.vips.processor.VipsImageProcessor
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import io.konifer.matchers.shouldBeSuccessful
import io.konifer.matchers.shouldHaveHttpError
import io.konifer.matchers.shouldHaveNoEmbeddedMetadata
import io.konifer.testInMemory
import io.konifer.testInMemoryHandle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.server.config.ApplicationConfigurationException
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.verify
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junitpioneer.jupiter.ClearEnvironmentVariable
import org.junitpioneer.jupiter.SetEnvironmentVariable
import org.koin.dsl.module
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

class OpenAiUploadRulesTest : BaseFunctionalTest() {
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `deployments without OpenAI rules can start without an API key`(configureLocalRule: Boolean) {
        val localConfiguration =
            if (configureLocalRule) {
                """
                rule-definitions.tree {
                    prompts = ["a tree"]
                    threshold = 0.5
                }
                """.trimIndent()
            } else {
                null
            }

        mockkObject(Siglip2ModelFiles) {
            val startups = if (configureLocalRule) 3 else 1
            repeat(startups) {
                testInMemoryHandle(configuration = localConfiguration).use { it.start() }
            }
            verify(exactly = if (configureLocalRule) startups else 0) { Siglip2ModelFiles.visionModel() }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", ", providers = [local]", ", providers = [local, openai]"])
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `API requiring local evaluation fails without models even with an OpenAI key`(
        providers: String,
        @TempDir directory: Path,
    ) {
        mockkObject(Siglip2ModelFiles) {
            every { Siglip2ModelFiles.modelDir() } returns directory
            testInMemoryHandle(configuration = "api.rule-evaluation { enabled = true$providers }").use { handle ->
                shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                    "Local rules require a complete, readable SigLIP2 model pack in $directory"
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["[openai]", "[local, openai]"])
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `API requiring OpenAI fails without a key even with models present`(providers: String) {
        testInMemoryHandle(configuration = "api.rule-evaluation { enabled = true, providers = $providers }").use { handle ->
            shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                "OPENAI_API_KEY is required when OpenAI rules are configured"
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `disabled API does not require providers`() {
        mockkObject(Siglip2ModelFiles) {
            testInMemoryHandle(configuration = "api.rule-evaluation { enabled = false, providers = [local, openai] }").use { it.start() }
            verify(exactly = 0) { Siglip2ModelFiles.modelDir() }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `configured local rules require models even with an OpenAI key`(
        @TempDir directory: Path,
    ) {
        mockkObject(Siglip2ModelFiles) {
            every { Siglip2ModelFiles.modelDir() } returns directory
            testInMemoryHandle(configuration = """rule-definitions.tree { prompts = ["tree"], threshold = 0.5 }""").use { handle ->
                shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                    "Local rules require a complete, readable SigLIP2 model pack in $directory"
            }
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `ad hoc evaluation loads local models only on first local request`() {
        mockkObject(Siglip2ModelFiles) {
            testInMemoryHandle(configuration = "api.rule-evaluation.enabled = true").use { handle ->
                handle.start()
                verify(exactly = 0) { Siglip2ModelFiles.visionModel() }
                handle.test {
                    val (bytes, attributes) = ImageFactory.testImage()
                    repeat(2) {
                        konifer()
                            .evaluateRules(
                                format = attributes.format,
                                bytes = bytes,
                                request =
                                    EvaluateRuleDefinitionsRequest(
                                        definitions = listOf(RuleDefinitionRequest("tree", listOf("a tree"), 0.5)),
                                    ),
                            ).shouldBeSuccessful()
                    }
                }
                verify(exactly = 1) { Siglip2ModelFiles.visionModel() }
            }
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `configured OpenAI upload rules require an API key at startup`() {
        testInMemoryHandle(configuration = configuration()).use { handle ->
            shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                "OPENAI_API_KEY is required when OpenAI rules are configured"
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `ad hoc OpenAI rules without an API key fail before any model preprocessing`() {
        val modelProcessor = spyk(VipsModelProcessor())
        testInMemory(
            configuration = "api.rule-evaluation.enabled = true",
            modules = listOf(module { single<VipsModelProcessor> { modelProcessor } }),
        ) {
            val (bytes, attributes) = ImageFactory.testImage()
            (val message, val code) =
                konifer()
                    .evaluateRules(
                        format = attributes.format,
                        bytes = bytes,
                        request =
                            EvaluateRuleDefinitionsRequest(
                                definitions =
                                    listOf(
                                        RuleDefinitionRequest("local-tree", listOf("a tree"), 0.5),
                                        RuleDefinitionRequest(
                                            "remote-tree",
                                            listOf("a tree"),
                                            0.5,
                                            RuleProvider.OPEN_AI,
                                            "gpt-6-luna",
                                        ),
                                    ),
                            ),
                    ) shouldHaveHttpError 400
            code shouldBe ErrorCode.INVALID_REQUEST
            message shouldBe "OpenAI rule evaluation is not enabled for the Rule Evaluation API"
        }
        verify(exactly = 0) { modelProcessor.process(any(), any(), any(), any()) }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `default API denies paid requests even with OpenAI upload rules and a key`() {
        val processor = spyk(VipsModelProcessor())
        val local = RuleDefinitionRequest("tree", listOf("tree"), 0.5)
        val remote = RuleDefinitionRequest("remote", listOf("tree"), 0.5, RuleProvider.OPEN_AI, "gpt-6-luna")
        DecisionsStub().use { stub ->
            mockkObject(ExternalSourceResolver) {
                testInMemory(
                    configuration = configuration(true, providers = null),
                    modules = listOf(stub.clientModule, module { single<VipsModelProcessor> { processor } }),
                ) {
                    val client = konifer()
                    val (bytes, attributes) = ImageFactory.testImage()
                    for (definitions in listOf(listOf(remote), listOf(local, remote))) {
                        val request = EvaluateRuleDefinitionsRequest(definitions = definitions)
                        val external = request.copy(source = AssetSourceRequest(http = HttpSource("http://127.0.0.1/image.jpg")))
                        for (response in listOf(
                            client.evaluateRules(format = attributes.format, bytes = bytes, request = request),
                            client.evaluateRules(external),
                        )) {
                            (response shouldHaveHttpError 400).code shouldBe ErrorCode.INVALID_REQUEST
                        }
                    }
                    verify(exactly = 0) { ExternalSourceResolver.resolve(any()) }
                    verify(exactly = 0) { processor.process(any(), any(), any(), any()) }
                    stub.clientCreations.get() shouldBe 0
                    stub.requests.size shouldBe 0
                    client.storeAsset("allowed/tree", attributes.format, StoreAssetRequest(), bytes).shouldBeSuccessful()
                    stub.requests.size shouldBe 1
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["[openai]", "[local, openai]"])
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `local upload rules remain independent of API providers`(providers: String) {
        val config =
            """
            api.rule-evaluation { enabled = true, providers = $providers }
            rule-definitions.tree { prompts = ["tree"], threshold = 0.0 }
            paths."/local/**".upload-ruleset { default = reject, accept-rules = [{ rule = tree }] }
            """.trimIndent()
        DecisionsStub().use { stub ->
            testInMemory(configuration = config, modules = listOf(stub.clientModule)) {
                val client = konifer()
                val (bytes, attributes) = ImageFactory.testImage()
                client.storeAsset("local/tree", attributes.format, StoreAssetRequest(), bytes).shouldBeSuccessful()
                val local = RuleDefinitionRequest("tree", listOf("tree"), 0.5)
                val remote = RuleDefinitionRequest("remote", listOf("tree"), 0.5, RuleProvider.OPEN_AI, "gpt-6-luna")
                val request = EvaluateRuleDefinitionsRequest(definitions = listOf(remote, local))
                val response = client.evaluateRules(format = attributes.format, bytes = bytes, request = request)
                if (providers == "[openai]") {
                    (response shouldHaveHttpError 400).code shouldBe ErrorCode.INVALID_REQUEST
                    stub.clientCreations.get() shouldBe 0
                    stub.requests.size shouldBe 0
                } else {
                    response
                        .shouldBeSuccessful()
                        .body.results
                        .map { it.name } shouldBe listOf("remote", "tree")
                    stub.requests.size shouldBe 1
                }
            }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `invalid rule requests fail before resolving sources or processing images`() {
        val processor = spyk(VipsModelProcessor())
        val local = RuleDefinitionRequest("tree", listOf("tree"), 0.5)
        val remote = local.copy(provider = RuleProvider.OPEN_AI, model = "test-model")
        val invalidRules =
            listOf(
                listOf(remote.copy(model = null)) to "OpenAI model must be specified for rule 'tree'",
                listOf(remote.copy(model = " ")) to "OpenAI model must be specified for rule 'tree'",
                listOf(remote.copy(prompts = listOf("a", "b"))) to "OpenAI rule 'tree' requires exactly one prompt",
                listOf(local.copy(model = "unknown")) to "Unsupported local model 'unknown' for rule 'tree'",
                listOf(local, remote.copy(name = "TREE")) to "Duplicate rule name 'tree'",
            )
        mockkObject(ExternalSourceResolver) {
            testInMemory(
                configuration = "api.rule-evaluation.enabled = true",
                modules =
                    listOf(
                        module {
                            single<VipsModelProcessor> { processor }
                            single<DecisionsClient> { error("Invalid rules must not initialize the OpenAI client") }
                        },
                    ),
            ) {
                val (bytes, attributes) = ImageFactory.testImage()
                val client = konifer()
                for ([definitions, message] in invalidRules) {
                    val request = EvaluateRuleDefinitionsRequest(definitions = definitions)
                    val external = request.copy(source = AssetSourceRequest(http = HttpSource("http://127.0.0.1/image.jpg")))
                    for (result in listOf(
                        client.evaluateRules(format = attributes.format, bytes = bytes, request = request),
                        client.evaluateRules(external),
                    )) {
                        (val actualMessage = message, val code) = result shouldHaveHttpError 400
                        code shouldBe ErrorCode.INVALID_REQUEST
                        actualMessage shouldBe message
                    }
                }
            }
            verify(exactly = 0) { ExternalSourceResolver.resolve(any()) }
        }
        verify(exactly = 0) { processor.process(any(), any(), any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `OpenAI rules work without local models`(
        enableApi: Boolean,
        @TempDir directory: Path,
    ) {
        mockkObject(Siglip2ModelFiles) {
            every { Siglip2ModelFiles.modelDir() } returns directory
            exerciseOpenAiRules(enableApi)
        }
    }

    private fun exerciseOpenAiRules(enableApi: Boolean) {
        val imageProcessor = spyk(VipsImageProcessor())
        DecisionsStub().use { stub ->
            val clientCreations = stub.clientCreations
            testInMemory(
                configuration = configuration(enableApi),
                modules = listOf(stub.clientModule, module { single<VipsImageProcessor> { imageProcessor } }),
            ) {
                val image = javaClass.getResourceAsStream("/images/metadata/exif-xmp-iptc.jpg")!!.use { it.readBytes() }
                val client = konifer()
                verifyEvaluationApi(image, enableApi, clientCreations)

                (val labels, val variants) =
                    client
                        .storeAsset("allowed/tree", ImageFormat.JPEG, StoreAssetRequest(), image)
                        .shouldBeSuccessful()
                        .body
                labels shouldBe mapOf("kind" to "tree")
                variants
                    .single()
                    .attributes.width shouldBe 200

                (val message, val code) =
                    client
                        .storeAsset(
                            path = "blocked/tree",
                            format = ImageFormat.JPEG,
                            request = StoreAssetRequest(),
                            bytes = image,
                        ) shouldHaveHttpError 400
                code shouldBe ErrorCode.ASSET_REJECTED
                message shouldBe "Tree uploads are blocked"

                clientCreations.get() shouldBe 1
            }
            verify(exactly = 1) { imageProcessor.preprocess(any(), any(), any(), any(), any()) }
            val requests = stub.requests
            requests.size shouldBe (if (enableApi) 3 else 2)
            if (enableApi) {
                requests.first().getValue("questions").jsonArray.map {
                    it.jsonObject
                        .getValue("instructions")
                        .jsonPrimitive.content
                } shouldBe listOf("Apple", "apple")
            }
            requests.forEach { request ->
                request.getValue("model").jsonPrimitive.content shouldBe "gpt-6-luna"
                val input =
                    request
                        .getValue("input")
                        .jsonArray
                        .single()
                        .jsonObject
                val image =
                    input
                        .getValue("content")
                        .jsonArray
                        .single()
                        .jsonObject
                val imageUrl = image.getValue("image_url").jsonPrimitive.content
                imageUrl shouldStartWith "data:image/jpeg;base64,/9j/"
                Base64.decode(imageUrl.substringAfter(',')).shouldHaveNoEmbeddedMetadata()
            }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `model batches run concurrently and the API returns rules in submission order`() {
        val secondBatchArrived = CountDownLatch(1)
        DecisionsStub { request ->
            val model = request.getValue("model").jsonPrimitive.content
            when (model) {
                "first-model" -> {
                    check(secondBatchArrived.await(5, TimeUnit.SECONDS)) { "Expected both model requests to be in flight" }
                    Reply.success(
                        model,
                        """[{"type":"predicate","name":"third","probability":0.9},{"type":"predicate","name":"first","probability":0.9}]""",
                        delayMillis = 300,
                    )
                }

                "second-model" -> {
                    secondBatchArrived.countDown()
                    Reply.success(model, """[{"type":"predicate","name":"second","probability":0.9}]""")
                }

                else -> {
                    error("Unexpected model $model")
                }
            }
        }.use { stub ->
            testInMemory(configuration = configuration(true), modules = listOf(stub.clientModule)) {
                val (bytes, attributes) = ImageFactory.testImage()
                val first = RuleDefinitionRequest("first", listOf("a tree"), 0.5, RuleProvider.OPEN_AI, "first-model")
                val rules = listOf(first, first.copy(name = "second", model = "second-model"), first.copy(name = "third"))
                val result =
                    konifer()
                        .evaluateRules(
                            format = attributes.format,
                            bytes = bytes,
                            request = EvaluateRuleDefinitionsRequest(definitions = rules),
                        ).shouldBeSuccessful()
                result.body.results.map { it.name } shouldBe rules.map { it.name }
                stub.requests.size shouldBe 2
            }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `inherited upload rules are split and the second batch can add an upload label`() {
        val model = "gpt-6-luna"
        val config =
            """
            rule-definitions {
                ${(1..400).joinToString("\n") {
                """tree-$it { provider = openai, model = $model, prompts = ["Is this tree $it?"], threshold = 0.5 }"""
            }}
                label { provider = openai, model = $model, prompts = ["Is this a tree?"], threshold = 0.5 }
            }
            paths {
                "/**".upload-ruleset.reject-rules = [${(1..400).joinToString(",") { "{ rule = tree-$it }" }}]
                "/blocked/**".upload-ruleset.modify-rules = [{ rule = label, labels = { second-batch = matched } }]
            }
            """.trimIndent()
        val failSmallBatch = AtomicBoolean()
        DecisionsStub { request ->
            val questions = request.getValue("questions").jsonArray
            val answers =
                questions.reversed().joinToString { question ->
                    val name = question.jsonObject.getValue("name")
                    val probability = if (name.jsonPrimitive.content == "label") 1.0 else 0.0
                    """{"name":$name,"type":"predicate","probability":$probability}"""
                }
            if (questions.size == 1 && failSmallBatch.get()) {
                Reply.invalidResponse(503, """{"error":{"message":"unavailable"}}""")
            } else {
                Reply.success(model, "[$answers]")
            }
        }.use { stub ->
            testInMemory(configuration = config, modules = listOf(stub.clientModule)) {
                val (bytes, attributes) = ImageFactory.testImage()
                val client = konifer()
                client
                    .storeAsset("blocked/tree", attributes.format, StoreAssetRequest(), bytes)
                    .shouldBeSuccessful()
                    .body.labels shouldBe mapOf("second-batch" to "matched")
                stub.requests.map { it.getValue("questions").jsonArray.size }.sorted() shouldBe listOf(1, 400)
                stub.requests
                    .single { it.getValue("questions").jsonArray.size == 1 }
                    .getValue("questions")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("name")
                    .jsonPrimitive.content shouldBe "label"
            }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `overall deadline aborts evaluation and upload without persisting an asset`() {
        DecisionsStub().use { stub ->
            stub.reply =
                Reply.success(
                    "gpt-6-luna",
                    """[{"type":"predicate","name":"remote-tree","probability":0.9}]""",
                    delayMillis = 8000,
                )
            val shortDeadline =
                module {
                    single { RuleDefinitionEvaluationService(get(), get(), evaluationTimeout = 5.seconds) }
                }
            testInMemory(configuration = configuration(true), modules = listOf(stub.clientModule, shortDeadline)) {
                val (bytes, attributes) = ImageFactory.testImage()
                val client = konifer()
                val rule = RuleDefinitionRequest("remote-tree", listOf("a tree"), 0.5, RuleProvider.OPEN_AI, "gpt-6-luna")
                val evaluationError =
                    client.evaluateRules(
                        format = attributes.format,
                        bytes = bytes,
                        request = EvaluateRuleDefinitionsRequest(definitions = listOf(rule)),
                    ) shouldHaveHttpError 504
                evaluationError.code shouldBe ErrorCode.RULE_EVALUATION_TIMEOUT
                val error =
                    client.storeAsset(
                        path = "blocked/tree",
                        format = attributes.format,
                        request = StoreAssetRequest(),
                        bytes = bytes,
                    ) shouldHaveHttpError 504
                error.code shouldBe ErrorCode.RULE_EVALUATION_TIMEOUT
                client.fetchAssetInfo("blocked/tree") shouldHaveHttpError 404
                stub.requests.size shouldBe 2
            }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `Decisions failures abort evaluation and uploads without retries or persistence`() {
        DecisionsStub().use { stub ->
            testInMemory(configuration = configuration(true), modules = listOf(stub.clientModule)) {
                val image = javaClass.getResourceAsStream("/images/metadata/exif-xmp-iptc.jpg")!!.use { it.readBytes() }
                val client = konifer()
                val remote = RuleDefinitionRequest("remote-tree", listOf("a tree"), 0.5, RuleProvider.OPEN_AI, "gpt-6-luna")

                suspend fun evaluate(vararg rules: RuleDefinitionRequest) =
                    client.evaluateRules(
                        format = ImageFormat.JPEG,
                        bytes = image,
                        request = EvaluateRuleDefinitionsRequest(definitions = rules.toList()),
                    )

                evaluate(remote).shouldBeSuccessful()
                for ([reply, case] in failures) {
                    stub.reply = reply
                    val before = stub.requests.size
                    (val actualMessage = message, val actualCode = code) = evaluate(remote) shouldHaveHttpError case.status
                    actualCode shouldBe case.code
                    actualMessage shouldBe case.message
                    for (path in listOf("allowed/tree", "blocked/tree")) {
                        (val message, val code) =
                            client
                                .storeAsset(
                                    path = path,
                                    format = ImageFormat.JPEG,
                                    request = StoreAssetRequest(),
                                    bytes = image,
                                ) shouldHaveHttpError case.status
                        code shouldBe case.code
                        message shouldBe case.message
                        client.fetchAssetInfo(path) shouldHaveHttpError 404
                    }
                    stub.requests.size shouldBe before + 3
                }
                stub.reply =
                    Reply.success(
                        "gpt-6-luna",
                        """[{"type":"predicate","name":"remote-tree","probability":1.0},{"type":"refusal","name":"other"}]""",
                    )
                evaluate(remote, remote.copy(name = "other")).shouldHaveHttpError(422).code shouldBe ErrorCode.RULE_EVALUATION_REFUSED
                stub.reply = null
                evaluate(remote).shouldBeSuccessful()
            }
        }
    }

    private data class ExpectedFailure(
        val status: Int,
        val code: ErrorCode,
        val message: String,
    )

    private val refused = ExpectedFailure(422, ErrorCode.RULE_EVALUATION_REFUSED, "Rule evaluation was refused")
    private val invalid = ExpectedFailure(502, ErrorCode.RULE_EVALUATION_INVALID_RESPONSE, "Invalid response from rule evaluation provider")
    private val unavailable = ExpectedFailure(503, ErrorCode.RULE_EVALUATION_UNAVAILABLE, "Rule evaluation provider is unavailable")
    private val timeout = ExpectedFailure(504, ErrorCode.RULE_EVALUATION_TIMEOUT, "Rule evaluation timed out")

    private val failures =
        listOf(
            Reply.success("gpt-6-luna", """[{"name":"remote-tree","type":"refusal"}]""") to refused,
            Reply.invalidResponse(200, """{"answers":[{"type":"choice","name":"remote-tree"}]}""") to invalid,
            Reply.invalidResponse(200, """{"answers":[{"type":"predicate","name":"remote-tree"}]}""") to invalid,
            Reply.invalidResponse(200, """{"answers":[null]}""") to invalid,
            Reply.invalidResponse(200, "{}") to invalid,
            Reply.invalidResponse(200, "null") to invalid,
            Reply.invalidResponse(200, "private malformed response") to invalid,
            Reply.invalidResponse(400, """{"error":{"message":"private model details"}}""") to invalid,
            Reply.invalidResponse(401, """{"error":{"message":"private credentials"}}""") to unavailable,
            Reply.invalidResponse(429, """{"error":{"message":"private quota"}}""") to unavailable,
            Reply.invalidResponse(500, """{"error":{"message":"private failure"}}""") to unavailable,
            Reply.invalidResponse(504, """{"error":{"message":"private failure"}}""") to timeout,
        )

    private suspend fun KoniferTestScope.verifyEvaluationApi(
        image: ByteArray,
        enableApi: Boolean,
        clientCreations: AtomicInteger,
    ) {
        val local = RuleDefinitionRequest("local-tree", listOf("a tree"), 0.5)
        val remote = RuleDefinitionRequest("remote-tree", listOf("a tree"), 0.5, RuleProvider.OPEN_AI, "gpt-6-luna")

        suspend fun evaluate(rules: List<RuleDefinitionRequest>) =
            konifer().evaluateRules(
                format = ImageFormat.JPEG,
                bytes = image,
                request = EvaluateRuleDefinitionsRequest(definitions = rules),
            )
        if (enableApi) {
            for (rules in listOf(listOf(local), listOf(local.copy(provider = RuleProvider.LOCAL)), listOf(remote, local))) {
                (val message, val code) = evaluate(rules) shouldHaveHttpError 400
                code shouldBe ErrorCode.INVALID_REQUEST
                message shouldBe "Local rule evaluation is not enabled for the Rule Evaluation API"
            }
            clientCreations.get() shouldBe 0
            val rules =
                listOf(
                    remote.copy(name = "company", prompts = listOf("Apple")),
                    remote.copy(name = "fruit", prompts = listOf("apple")),
                )
            val results = evaluate(rules).shouldBeSuccessful().body.results
            results.map { it.name } shouldBe listOf("company", "fruit")
            results.map { it.promptScores.single().prompt } shouldBe listOf("Apple", "apple")
            results.all { it.matched } shouldBe true
        } else {
            evaluate(listOf(local)) shouldHaveHttpError 404
            clientCreations.get() shouldBe 0
        }
    }

    private fun configuration(
        enableApi: Boolean = false,
        providers: String? = "[openai]",
    ) = """
        api.rule-evaluation.enabled = $enableApi
        ${providers?.let { "api.rule-evaluation.providers = $it" }.orEmpty()}
        variant-profiles.thumb { width = 64 }
        rule-definitions {
            remote-tree {
                provider = openai
                model = gpt-6-luna
                prompts = ["a tree"]
                threshold = 0.5
            }
        }
        paths {
            "/allowed/**" {
                transform.preprocessing {
                    enabled = true
                    width = 200
                }
                upload-ruleset {
                    default = reject
                    accept-rules = [{ rule = remote-tree }]
                    modify-rules = [{ rule = remote-tree, labels = { kind = tree } }]
                }
            }
            "/blocked/**" {
                transform.eager-variants = [thumb]
                upload-ruleset {
                    default = accept
                    reject-rules = [{ rule = remote-tree, violation-response = "Tree uploads are blocked" }]
                }
            }
        }
        """.trimIndent()
}
