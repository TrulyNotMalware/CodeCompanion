package dev.notypie.application.common

import dev.notypie.common.jsonMapper
import dev.notypie.domain.common.IdempotencyData
import java.security.MessageDigest
import java.util.UUID

private const val DEFAULT_IDEMPOTENCY_TIME_WINDOW_MS = 1000L
private const val DEFAULT_IDEMPOTENCY_DELIMITER = "|"

object IdempotencyCreator {
    fun create(data: String, currentTimeMillis: Long = System.currentTimeMillis()): UUID {
        val seed = currentTimeMillis / DEFAULT_IDEMPOTENCY_TIME_WINDOW_MS
        val combinedInput = "$data$DEFAULT_IDEMPOTENCY_DELIMITER$seed"
        return UUID.nameUUIDFromBytes(combinedInput.toByteArray())
    }

    fun create(data: IdempotencyData, currentTimeMillis: Long = System.currentTimeMillis()): UUID =
        create(data = fingerprint(data = data), currentTimeMillis = currentTimeMillis)

    private fun fingerprint(data: IdempotencyData): String {
        val bytes = jsonMapper.writeValueAsBytes(data)
        return MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
    }
}
