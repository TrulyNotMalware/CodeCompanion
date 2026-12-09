package dev.notypie.application.common

import dev.notypie.common.jsonMapper
import dev.notypie.domain.TEST_LIST_HANDLE
import dev.notypie.domain.TEST_SLACK_RESPONSE_URL
import dev.notypie.domain.command.createInboundInteraction
import dev.notypie.domain.command.createInteractionInboundCommand
import dev.notypie.domain.command.createInteractionResponseInboundCommand
import dev.notypie.domain.command.createMentionInboundCommand
import dev.notypie.domain.command.createSlashInboundCommand
import dev.notypie.domain.command.inbound.ReplyHandle
import dev.notypie.domain.common.IdempotencyData
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.security.MessageDigest
import java.util.UUID

data class TestIdempotencyData(
    val value: String,
) : IdempotencyData

data class NonSerializableInner(
    val text: String,
)

data class NestedNonSerializableIdempotencyData(
    val wrapper: NonSerializableInner,
) : IdempotencyData

class IdempotencyCreatorTest :
    BehaviorSpec({

        given("IdempotencyCreator.create with String") {
            `when`("called with same data and same time window") {
                val timeMillis = 1000L
                val result1 = IdempotencyCreator.create(data = "test", currentTimeMillis = timeMillis)
                val result2 = IdempotencyCreator.create(data = "test", currentTimeMillis = timeMillis)

                then("should return the same UUID") {
                    result1 shouldBe result2
                }
            }

            `when`("called with same data but different time window") {
                val result1 = IdempotencyCreator.create(data = "test", currentTimeMillis = 1000L)
                val result2 = IdempotencyCreator.create(data = "test", currentTimeMillis = 2000L)

                then("should return different UUIDs") {
                    result1 shouldNotBe result2
                }
            }

            `when`("called with different data but same time window") {
                val timeMillis = 1000L
                val result1 = IdempotencyCreator.create(data = "data1", currentTimeMillis = timeMillis)
                val result2 = IdempotencyCreator.create(data = "data2", currentTimeMillis = timeMillis)

                then("should return different UUIDs") {
                    result1 shouldNotBe result2
                }
            }

            `when`("called within the same 1-second window") {
                val result1 = IdempotencyCreator.create(data = "test", currentTimeMillis = 1001L)
                val result2 = IdempotencyCreator.create(data = "test", currentTimeMillis = 1999L)

                then("should return the same UUID because seed is timeMillis / 1000") {
                    result1 shouldBe result2
                }
            }

            `when`("called at the boundary of time windows") {
                val result1 = IdempotencyCreator.create(data = "test", currentTimeMillis = 999L)
                val result2 = IdempotencyCreator.create(data = "test", currentTimeMillis = 1000L)

                then("should return different UUIDs across window boundary") {
                    result1 shouldNotBe result2
                }
            }
        }

        given("IdempotencyCreator.create with IdempotencyData") {
            `when`("called with same data and same time window") {
                val data = TestIdempotencyData(value = "test")
                val timeMillis = 5000L
                val result1 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                val result2 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)

                then("should return the same UUID") {
                    result1 shouldBe result2
                }
            }

            `when`("called with different data") {
                val timeMillis = 5000L
                val result1 =
                    IdempotencyCreator.create(
                        data = TestIdempotencyData(value = "a"),
                        currentTimeMillis = timeMillis,
                    )
                val result2 =
                    IdempotencyCreator.create(
                        data = TestIdempotencyData(value = "b"),
                        currentTimeMillis = timeMillis,
                    )

                then("should return different UUIDs") {
                    result1 shouldNotBe result2
                }
            }

            `when`("IdempotencyData contains a field whose type does NOT implement java.io.Serializable") {
                val data =
                    NestedNonSerializableIdempotencyData(
                        wrapper = NonSerializableInner(text = "nested-value"),
                    )
                val timeMillis = 5000L

                then("Jackson-based serializer should succeed without NotSerializableException") {
                    val result1 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    val result2 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    result1 shouldBe result2
                }
            }

            `when`("called twice with the same real InboundCommand (app_mention) in the same time window") {
                val data = createMentionInboundCommand()
                val timeMillis = 5000L

                then("should return the same UUID — idempotency preserved (regression for seeds jitter)") {
                    val key1 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    val key2 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    key1 shouldBe key2
                }
            }

            `when`("called with a real InboundCommand wrapping an InboundInteraction payload") {
                val data = createInteractionInboundCommand()
                val timeMillis = 5000L

                then("Jackson should serialize the neutral nested payload without NotSerializableException") {
                    val key = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    key.shouldNotBeNull()
                }
            }

            `when`("called with a slash InboundCommand whose payload nests a @JvmInline TriggerHandle") {
                val data = createSlashInboundCommand(triggerId = "T-12345")
                val timeMillis = 5000L

                then("Jackson should serialize the value-class handle cleanly and stay idempotent") {
                    val key1 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    val key2 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                    key1.shouldNotBeNull()
                    key1 shouldBe key2
                }
            }
        }

        given("interaction InboundCommands that differ only in their reply handle") {
            val interactionKey = UUID.randomUUID()
            val timeMillis = 5000L

            fun keyFor(replyUrl: String): UUID =
                IdempotencyCreator.create(
                    data =
                        createInteractionResponseInboundCommand(
                            interaction =
                                createInboundInteraction(
                                    reply = ReplyHandle(raw = replyUrl),
                                    idempotencyKey = interactionKey,
                                ),
                        ),
                    currentTimeMillis = timeMillis,
                )

            `when`("their keys are created in the same time window") {
                val first = keyFor(replyUrl = TEST_SLACK_RESPONSE_URL)
                val again = keyFor(replyUrl = TEST_SLACK_RESPONSE_URL)
                val other = keyFor(replyUrl = TEST_LIST_HANDLE)

                then("the key follows the raw URL: the same URL gives the same key, another URL another key") {
                    again shouldBe first
                    other shouldNotBe first
                }
            }
        }

        given("the IdempotencyData fingerprint behind IdempotencyCreator.create") {
            val timeMillis = 1000L

            `when`("called twice with the same data in one time window") {
                val data = TestIdempotencyData(value = "hello")
                val result1 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)
                val result2 = IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis)

                then("should produce the same UUID") {
                    result1 shouldBe result2
                }
            }

            `when`("called with different data") {
                val hello = TestIdempotencyData(value = "hello")
                val world = TestIdempotencyData(value = "world")
                val result1 = IdempotencyCreator.create(data = hello, currentTimeMillis = timeMillis)
                val result2 = IdempotencyCreator.create(data = world, currentTimeMillis = timeMillis)

                then("should produce different UUIDs") {
                    result1 shouldNotBe result2
                }
            }

            `when`("called with data") {
                val data = TestIdempotencyData(value = "test")
                val digest = MessageDigest.getInstance("SHA-256").digest(jsonMapper.writeValueAsBytes(data))
                val expectedHex = digest.joinToString(separator = "") { "%02x".format(it) }

                then("the key is the string key of the lowercase hex SHA-256 of the JSON bytes") {
                    IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis) shouldBe
                        IdempotencyCreator.create(data = expectedHex, currentTimeMillis = timeMillis)
                }

                then("the key is the UUID the pre-refactor serializer produced for the same data and time") {
                    IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis) shouldBe
                        UUID.fromString("d628069b-05cb-3ff2-831e-2f0febb2d22a")
                }
            }

            `when`("called with data holding a non-Serializable nested field") {
                val data =
                    NestedNonSerializableIdempotencyData(
                        wrapper = NonSerializableInner(text = "value"),
                    )

                then("should create a key without throwing NotSerializableException") {
                    shouldNotThrowAny { IdempotencyCreator.create(data = data, currentTimeMillis = timeMillis) }
                }
            }
        }
    })
