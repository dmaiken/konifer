package io.konifer.infrastructure.datastore.postgres.scheduling

import com.github.f4b6a3.uuid.UuidCreator
import io.konifer.infrastructure.datastore.postgres.getNonNull
import io.ktor.util.logging.KtorSimpleLogger
import konifer.jooq.tables.references.ASSET_VARIANT
import konifer.jooq.tables.references.OUTBOX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.kotlin.coroutines.transactionCoroutine
import reactor.core.publisher.Flux
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.util.UUID

object FailedVariantSweeper {
    const val TASK_NAME = "failed-variant-sweeper"
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    suspend fun invoke(
        dslContext: DSLContext,
        olderThan: Duration = Duration.ofMinutes(5),
    ) {
        logger.info("Sweeping failed variants...")

        val result =
            Flux
                .from(
                    dslContext
                        .select(ASSET_VARIANT.ID, ASSET_VARIANT.OBJECT_STORE_BUCKET, ASSET_VARIANT.OBJECT_STORE_KEY)
                        .from(ASSET_VARIANT)
                        .where(ASSET_VARIANT.UPLOADED_AT.isNull)
                        .and(ASSET_VARIANT.ORIGINAL_VARIANT.eq(false))
                        .and(
                            ASSET_VARIANT.CREATED_AT.lessOrEqual(
                                OffsetDateTime.now(UTC).minusSeconds(olderThan.toSeconds()),
                            ),
                        ).orderBy(ASSET_VARIANT.CREATED_AT),
                ).asFlow()
                .map {
                    FailedVariant(
                        variantId = it.getNonNull(ASSET_VARIANT.ID),
                        objectStoreBucket = it.getNonNull(ASSET_VARIANT.OBJECT_STORE_BUCKET),
                        objectStoreKey = it.getNonNull(ASSET_VARIANT.OBJECT_STORE_KEY),
                    )
                }.toList()

        logger.info("Found ${result.size} failed variants to sweep")
        var errorCount = 0
        result.forEach { (val variantId, val objectStoreBucket, val objectStoreKey) ->
            val _ =
                runCatching {
                    dslContext.transactionCoroutine { trx ->
                        trx
                            .dsl()
                            .deleteFrom(ASSET_VARIANT)
                            .where(ASSET_VARIANT.ID.eq(variantId))
                            .awaitFirstOrNull()
                        val event =
                            VariantDeletedEvent(
                                objectStoreBucket = objectStoreBucket,
                                objectStoreKey = objectStoreKey,
                            )
                        trx
                            .dsl()
                            .insertInto(OUTBOX)
                            .set(OUTBOX.ID, UuidCreator.getTimeOrderedEpoch())
                            .set(OUTBOX.EVENT_TYPE, event.eventType)
                            .set(OUTBOX.PAYLOAD, JSONB.valueOf(Json.encodeToString(event)))
                            .set(OUTBOX.CREATED_AT, OffsetDateTime.now(UTC))
                            .awaitFirstOrNull()
                    }
                }.onFailure {
                    if (it is CancellationException) {
                        currentCoroutineContext().ensureActive()
                    }
                }.onFailure { e ->
                    errorCount++
                    logger.error("Failed to delete variant $variantId", e)
                }.getOrNull()

            logger.info("Swept ${result.size - errorCount} failed variants with $errorCount errors")
        }
    }
}

data class FailedVariant(
    val variantId: UUID,
    val objectStoreBucket: String,
    val objectStoreKey: String,
)
