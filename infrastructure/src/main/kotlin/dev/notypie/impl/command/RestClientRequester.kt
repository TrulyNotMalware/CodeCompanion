package dev.notypie.impl.command

import dev.notypie.common.runCatchingExceptions
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

private val log = KotlinLogging.logger {}

class RestClientRequester(
    val baseUrl: String,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
    private val connectTimeout: Duration = DEFAULT_CONNECT_TIMEOUT,
    private val readTimeout: Duration = DEFAULT_READ_TIMEOUT,
) : RestRequester {
    companion object {
        const val SLACK_API_BASE_URL = "https://slack.com/api/"
        val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(3L)
        val DEFAULT_READ_TIMEOUT: Duration = SLACK_CALL_TIMEOUT
        const val DEFAULT_CONTENT_TYPE = "application/json; charset=utf-8"
        const val BEARER_PREFIX = "Bearer "
    }

    private val restClient: RestClient =
        restClientBuilder
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build())
                    .apply { setReadTimeout(readTimeout) },
            ).baseUrl(baseUrl)
            .defaultHeader(HttpHeaders.CONTENT_TYPE, DEFAULT_CONTENT_TYPE)
            .build()

    override fun <T : Any> safeGet(
        uri: String,
        authorizationHeader: String?,
        responseType: Class<T>,
        uriVariables: Map<String, Any>,
    ): Result<ResponseEntity<T>> =
        runCatchingExceptions {
            validateUri(uri)
            log.debug { "Executing HTTP request: GET $uri" }
            restClient
                .get()
                .uri(uri, uriVariables)
                .addAuthorizationIfPresent(authorizationHeader = authorizationHeader)
                .retrieve()
                .toEntity(responseType)
                .also {
                    log.debug { "Http request successful : GET $uri" }
                }
        }.onFailure { e ->
            log.error(throwable = e) { "Http request failed : GET $uri" }
        }

    private fun RestClient.RequestHeadersSpec<*>.addAuthorizationIfPresent(authorizationHeader: String?) =
        apply {
            takeIf { !authorizationHeader.isNullOrBlank() }
                ?.header(HttpHeaders.AUTHORIZATION, "$BEARER_PREFIX$authorizationHeader")
        }

    private fun validateUri(uri: String) =
        require(!(baseUrl.isBlank() && uri.isBlank())) {
            "Both baseUrl and uri cannot be blank."
        }
}
