package dev.notypie.application.security

import com.ninjasquad.springmockk.MockkBean
import dev.notypie.impl.agent.AgentGateway
import dev.notypie.impl.command.event.MessageDispatcher
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private const val URL_VERIFICATION_CHALLENGE = "servlet-chain-challenge"
private const val REFERENCE_URL_VERIFICATION_BODY =
    "{\"type\":\"url_verification\",\"challenge\":\"$URL_VERIFICATION_CHALLENGE\"}"
private const val REFERENCE_URL_VERIFICATION_SIGNATURE =
    "v0=3cbb3c851938a38ffebcdffbffe89838d209045a9a755d99afa10fa4a9178a38"

@TestConfiguration(proxyBeanMethods = false)
class ReferenceTimeSignatureVerifierConfiguration {
    @Bean
    @Primary
    fun referenceTimeSignatureVerifier(): SlackSignatureVerifier =
        SlackSignatureVerifier(
            clock = Clock.fixed(Instant.ofEpochSecond(REFERENCE_TIMESTAMP.toLong()), ZoneOffset.UTC),
        )
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:application-servlet-chain;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.threads.virtual.enabled=true",
        "spring.datasource.hikari.maximum-pool-size=20",
        "slack.app.api.token=xoxb-servlet-chain-test",
        "slack.app.api.signing-secret=$REFERENCE_SIGNING_SECRET",
    ],
)
@Import(ReferenceTimeSignatureVerifierConfiguration::class)
@DirtiesContext
@ApplyExtension(extensions = [SpringExtension::class])
class SlackRequestVerificationServletChainTest
    @Autowired
    constructor(
        @LocalServerPort port: Int,
        @MockkBean(relaxed = true) private val messageDispatcher: MessageDispatcher,
        @MockkBean private val agentGateway: AgentGateway,
    ) : BehaviorSpec({
            val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
            afterSpec { client.close() }

            fun postUrlVerification(signatureHeaders: Map<String, String>): HttpResponse<String> =
                client.send(
                    HttpRequest
                        .newBuilder(URI.create("http://127.0.0.1:$port/api/slack/events"))
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .apply { signatureHeaders.forEach { (name, value) -> header(name, value) } }
                        .POST(HttpRequest.BodyPublishers.ofString(REFERENCE_URL_VERIFICATION_BODY))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )

            given("the application on an embedded server with a Slack signing secret") {
                `when`("an unsigned url_verification request reaches /api/slack/events") {
                    val response = postUrlVerification(signatureHeaders = emptyMap())

                    then("the servlet chain answers 401 before the controller can echo the challenge") {
                        response.statusCode() shouldBe 401
                        response.body() shouldNotContain URL_VERIFICATION_CHALLENGE
                    }
                }

                `when`("the same request carries a signature computed outside the JVM") {
                    val response =
                        postUrlVerification(
                            signatureHeaders =
                                mapOf(
                                    SlackHeaders.REQUEST_TIMESTAMP to REFERENCE_TIMESTAMP,
                                    SlackHeaders.SIGNATURE to REFERENCE_URL_VERIFICATION_SIGNATURE,
                                ),
                        )

                    then("it passes the filter and the controller echoes only the challenge") {
                        response.statusCode() shouldBe 200
                        response.body() shouldBe "{\"challenge\":\"$URL_VERIFICATION_CHALLENGE\"}"
                    }
                }
            }
        })
