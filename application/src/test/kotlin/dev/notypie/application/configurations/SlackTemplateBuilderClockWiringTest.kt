package dev.notypie.application.configurations

import dev.notypie.application.outbox.MutableClock
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.command.createApprovalContents
import dev.notypie.impl.command.RestRequester
import dev.notypie.impl.command.dto.SlackUserProfileDto
import dev.notypie.impl.command.dto.createProfile
import dev.notypie.templates.SlackTemplateBuilder
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.http.ResponseEntity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

class SlackTemplateBuilderClockWiringTest :
    BehaviorSpec({
        given("the template builder bean built by SlackRequestBuilderConfiguration in a Spring context with a Clock") {
            val clock = MutableClock(current = Instant.parse("2026-12-04T00:00:00Z"))
            val profileLookups = AtomicInteger(0)
            val requester = mockk<RestRequester>()
            every {
                requester.safeGet(
                    uri = "users.profile.get?user={user}",
                    authorizationHeader = any(),
                    responseType = SlackUserProfileDto::class.java,
                    uriVariables = mapOf("user" to TEST_USER_ID),
                )
            } answers {
                profileLookups.incrementAndGet()
                Result.success(
                    ResponseEntity.ok(SlackUserProfileDto(ok = true, profile = createProfile(displayName = "junho"))),
                )
            }
            val context =
                AnnotationConfigApplicationContext().apply {
                    addBeanFactoryPostProcessor(LazyInitializationBeanFactoryPostProcessor())
                    registerBean(AppConfig::class.java, Supplier { AppConfig() })
                    registerBean(RestRequester::class.java, Supplier { requester })
                    registerBean(Clock::class.java, Supplier<Clock> { clock })
                    register(SlackRequestBuilderConfiguration::class.java)
                    refresh()
                }
            afterSpec { context.close() }
            val templateBuilder = context.getBean(SlackTemplateBuilder::class.java)
            val approval = createApprovalContents(publisherId = TEST_USER_ID)

            `when`("an approval renders twice, the Clock passes the 30-minute profile TTL, and it renders again") {
                templateBuilder.approvalTemplate(
                    headLineText = "Approval",
                    approvalContents = approval,
                    routingExtras = emptyList(),
                )
                templateBuilder.approvalTemplate(
                    headLineText = "Approval",
                    approvalContents = approval,
                    routingExtras = emptyList(),
                )
                val lookupsBeforeExpiry = profileLookups.get()
                clock.advance(by = Duration.ofMinutes(31L))
                templateBuilder.approvalTemplate(
                    headLineText = "Approval",
                    approvalContents = approval,
                    routingExtras = emptyList(),
                )

                then("the second render hits the cache and the expiry on that Clock asks users.profile.get again") {
                    lookupsBeforeExpiry shouldBe 1
                    profileLookups.get() shouldBe 2
                }
            }
        }
    })
