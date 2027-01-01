package io.konifer.infrastructure.rules.inference.embedding

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.rules.inference.EmbeddingModel
import io.konifer.infrastructure.rules.inference.OnnxSessionFactory
import io.konifer.infrastructure.rules.inference.Siglip2Tokenizer
import io.konifer.infrastructure.rules.inference.Siglip2Tokens
import io.konifer.infrastructure.vips.processor.ImageTensor
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS

class Siglip2ShutdownTest {
    private val environment = OrtEnvironment.getEnvironment()
    private val sessionFactory = mockk<OnnxSessionFactory>()
    private val session = mockk<OrtSession>(relaxUnitFun = true)
    private val tokenizer = mockk<Siglip2Tokenizer>(relaxUnitFun = true)
    private val cache = InMemoryEmbeddingCacheRepository()
    private val prompt = RulePrompt("a tree")
    private val rule =
        RuleDefinition(
            model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
            name = RuleName("tree"),
            prompts = listOf(prompt),
            threshold = RuleDefinitionThreshold(0.5),
        )

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `shutdown waits for text warmup to finish creating the session`(allowCacheMiss: Boolean) {
        val creation = NativeOperation()
        every { sessionFactory.create(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT) } answers {
            creation.pause()
            session
        }

        val service = textService(configuredRules = listOf(rule), allowCacheMiss = allowCacheMiss)
        try {
            creation.awaitEntry()
            closeDuring(service, creation) {
                verify(exactly = 0) { session.close() }
                verify(exactly = 0) { tokenizer.close() }
            }
            service.close()
            verify(exactly = 1) { session.close() }
            verify(exactly = 1) { tokenizer.close() }
            verify(exactly = 0) { tokenizer.encodeBatch(any()) }
        } finally {
            creation.release.countDown()
            service.close()
        }
    }

    @Test
    fun `shutdown waits for an on demand text inference`() {
        val inference = NativeOperation()
        val failure = IllegalStateException("Text inference finished")
        every { sessionFactory.create(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT) } returns session
        every { tokenizer.encodeBatch(any()) } returns listOf(Siglip2Tokens(longArrayOf(1), longArrayOf(1)))
        every { session.inputNames } returns setOf("input_ids")
        every { session.run(any<Map<String, OnnxTensor>>()) } answers {
            inference.pause()
            throw failure
        }

        textService().use { service ->
            val request = FutureTask { runCatching { runBlocking { service.generateEmbeddings(listOf(prompt)) } } }
            Thread.ofPlatform().daemon().start(request)
            try {
                inference.awaitEntry()
                closeDuring(service, inference) {
                    verify(exactly = 0) { session.close() }
                    verify(exactly = 0) { tokenizer.close() }
                }
                request.get(5, SECONDS).exceptionOrNull()?.message shouldBe failure.message
                shouldThrow<IllegalStateException> { runBlocking { service.generateEmbeddings(listOf(prompt)) } }
                verify(exactly = 1) { session.close() }
                verify(exactly = 1) { tokenizer.close() }
            } finally {
                inference.release.countDown()
            }
        }
    }

    @Test
    fun `shutdown waits for vision inference and closes the session once`() {
        val inference = NativeOperation()
        val failure = IllegalStateException("Vision inference finished")
        val tensor = ImageTensor(FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1, 1))
        every { sessionFactory.create(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_VISION) } returns session
        every { session.run(any<Map<String, OnnxTensor>>()) } answers {
            inference.pause()
            throw failure
        }

        Siglip2ContentEmbeddingService(environment, sessionFactory).use { service ->
            val request = FutureTask { runCatching { service.generateEmbeddings(tensor) } }
            Thread.ofPlatform().daemon().start(request)
            try {
                inference.awaitEntry()
                closeDuring(service, inference) {
                    verify(exactly = 0) { session.close() }
                    shouldThrow<IllegalStateException> { service.generateEmbeddings(tensor) }
                }
                request.get(5, SECONDS).exceptionOrNull()?.message shouldBe failure.message
                service.close()
                shouldThrow<IllegalStateException> { service.generateEmbeddings(tensor) }
                verify(exactly = 1) { session.close() }
            } finally {
                inference.release.countDown()
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `warmup closes the tokenizer if session creation fails`(allowCacheMiss: Boolean) {
        val failure = IllegalStateException("Could not create the text session")
        every { sessionFactory.create(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT) } throws failure

        textService(configuredRules = listOf(rule), allowCacheMiss = allowCacheMiss).use { service ->
            shouldThrow<IllegalStateException> { runBlocking { service.generateEmbeddings(listOf(prompt)) } }.message shouldBe
                failure.message
            verify(exactly = 1) { tokenizer.close() }
        }
        verify(exactly = 1) { tokenizer.close() }
    }

    @Test
    fun `cached warmup and unused services need no native resources`() {
        runBlocking {
            cache.storeAll(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT, mapOf("this is a photo of a tree" to floatArrayOf(1f)))
        }
        val unexpectedTokenizer = { error("Tokenizer must stay uninitialized") }
        textService(tokenizerFactory = unexpectedTokenizer).close()
        textService(configuredRules = listOf(rule), allowCacheMiss = false, tokenizerFactory = unexpectedTokenizer).use { service ->
            runBlocking { service.generateEmbeddings(listOf(prompt)).getValue(prompt).single() } shouldBe 1f
        }
        verify(exactly = 0) { sessionFactory.create(any()) }
    }

    private fun textService(
        configuredRules: List<RuleDefinition> = emptyList(),
        allowCacheMiss: Boolean = true,
        tokenizerFactory: () -> Siglip2Tokenizer = { tokenizer },
    ) = Siglip2RulePromptEmbeddingService(
        ortEnvironment = environment,
        onnxSessionFactory = sessionFactory,
        ruleDefinitions = configuredRules,
        embeddingCacheRepository = cache,
        tokenizerFactory = tokenizerFactory,
        allowEmbeddingCacheMiss = allowCacheMiss,
    )

    private fun closeDuring(
        service: AutoCloseable,
        operation: NativeOperation,
        whileClosing: () -> Unit,
    ) {
        val shutdown = FutureTask { service.close() }
        val thread = Thread.ofPlatform().daemon().start(shutdown)
        try {
            await().atMost(5, SECONDS).until {
                thread.state in setOf(Thread.State.WAITING, Thread.State.TIMED_WAITING)
            }
            whileClosing()
        } finally {
            operation.release.countDown()
        }
        shutdown.get(5, SECONDS)
    }

    private class NativeOperation {
        private val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun pause() {
            entered.countDown()
            check(release.await(15, SECONDS)) { "Native operation was not released" }
        }

        fun awaitEntry() {
            entered.await(5, SECONDS) shouldBe true
        }
    }
}
