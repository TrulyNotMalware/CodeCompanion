package dev.notypie.application.configurations

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.common.serialization.StringDeserializer
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration
import org.springframework.boot.kafka.autoconfigure.KafkaProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer

class CdcConsumerConfigurationTest :
    BehaviorSpec({
        val cdcProperties =
            arrayOf(
                "slack.app.mode.outbox-reading-strategy=CDC",
                "slack.app.mode.cdc.topic=cdc.code_companion.outbox_message",
                "spring.kafka.bootstrap-servers=127.0.0.1:1",
                "spring.kafka.admin.auto-create=false",
            )

        given("the CDC consumer mode") {
            `when`("Boot's Kafka auto-configuration provides the KafkaTemplate") {
                val contextRunner =
                    ApplicationContextRunner()
                        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration::class.java))
                        .withUserConfiguration(CdcConsumerConfiguration::class.java, AppConfigBinding::class.java)
                        .withBean(SimpleMeterRegistry::class.java)
                        .withPropertyValues(*cdcProperties)

                then("the dead-letter recovery publishes through producers derived from that template") {
                    contextRunner.run { context ->
                        context.startupFailure shouldBe null
                        context
                            .getBean(CdcDeadLetterRecovery::class.java)
                            .recoverer.deadLetter
                            .shouldBeInstanceOf<CountingRecordRecoverer>()
                            .delegate
                            .shouldBeInstanceOf<DeadLetterPublishingRecoverer>()
                    }
                }
            }

            `when`("the consumer factory is built from spring.kafka properties") {
                val contextRunner =
                    ApplicationContextRunner()
                        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration::class.java))
                        .withUserConfiguration(CdcConsumerConfiguration::class.java, AppConfigBinding::class.java)
                        .withBean(SimpleMeterRegistry::class.java)
                        .withPropertyValues(
                            *cdcProperties,
                            "spring.kafka.consumer.group-id=cdc-spec",
                            "spring.kafka.consumer.value-deserializer=${JacksonJsonDeserializer::class.java.name}",
                            "spring.kafka.properties.client.rack=test-rack",
                        )

                then("consumer and shared properties reach it") {
                    contextRunner.run { context ->
                        val configuration = context.getBean(ConsumerFactory::class.java).configurationProperties
                        configuration[ConsumerConfig.GROUP_ID_CONFIG] shouldBe "cdc-spec"
                        configuration["client.rack"] shouldBe "test-rack"
                    }
                }

                then("both deserializers sit behind ErrorHandlingDeserializer, which keeps the configured delegates") {
                    contextRunner.run { context ->
                        val configuration = context.getBean(ConsumerFactory::class.java).configurationProperties
                        configuration[ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG] shouldBe
                            ErrorHandlingDeserializer::class.java
                        configuration[ErrorHandlingDeserializer.KEY_DESERIALIZER_CLASS] shouldBe
                            StringDeserializer::class.java
                        configuration[ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG] shouldBe
                            ErrorHandlingDeserializer::class.java
                        configuration[ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS] shouldBe
                            JacksonJsonDeserializer::class.java
                    }
                }
            }

            `when`("no KafkaTemplate bean exists") {
                val contextRunner =
                    ApplicationContextRunner()
                        .withUserConfiguration(CdcConsumerConfiguration::class.java, AppConfigBinding::class.java)
                        .withBean(KafkaProperties::class.java)
                        .withBean(SimpleMeterRegistry::class.java)
                        .withPropertyValues(*cdcProperties)

                then("startup fails instead of running a consumer that can only drop poison records") {
                    contextRunner.run { context ->
                        context.startupFailure.shouldBeInstanceOf<Throwable>().stackTraceToString() shouldContain
                            "KafkaTemplate"
                    }
                }
            }
        }
    })
