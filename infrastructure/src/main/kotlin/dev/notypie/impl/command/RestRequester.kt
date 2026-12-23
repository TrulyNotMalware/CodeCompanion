package dev.notypie.impl.command

import org.springframework.http.ResponseEntity

interface RestRequester {
    fun <T : Any> safeGet(
        uri: String,
        authorizationHeader: String?,
        responseType: Class<T>,
        uriVariables: Map<String, Any> = emptyMap(),
    ): Result<ResponseEntity<T>>
}
