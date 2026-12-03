package com.scoopai.tools.llm

import ai.koog.http.client.KoogHttpClient
import ai.koog.http.client.java.fromJavaHttpClient
import ai.koog.http.client.mergeHeaders
import com.scoopai.tools.http.HttpClients
import com.scoopai.tools.http.ProxyConfig
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.URI
import java.time.Duration

/**
 * Koog HTTP factory built on a proxy-aware JDK client. Koog's Java factory cannot accept a
 * pre-built HttpClient, so the public fromJavaHttpClient escape hatch is wrapped instead.
 */
internal class ProxiedKoogHttpClientFactory(
    private val proxy: ProxyConfig,
) : KoogHttpClient.Factory {
    override fun create(
        clientName: String,
        baseUrl: String,
        headers: Map<String, String>,
        queryParameters: Map<String, String>,
        requestTimeoutMillis: Long,
        connectTimeoutMillis: Long,
        socketTimeoutMillis: Long,
        json: Json,
    ): KoogHttpClient {
        val jdkClient = HttpClients.create(proxy, Duration.ofMillis(connectTimeoutMillis))
        val delegate = KoogHttpClient.fromJavaHttpClient(clientName, KotlinLogging.logger {}, jdkClient, json)
        return ConfiguredKoogHttpClient(
            delegate = delegate,
            baseUrl = baseUrl,
            headers = headers,
            queryParameters = queryParameters,
            requestTimeoutMillis = requestTimeoutMillis,
            proxy = proxy,
        )
    }
}

/**
 * Re-applies the Koog factory contract on top of a pre-built JDK-backed client. Foldable
 * once the Koog version in use lets fromJavaHttpClient carry baseUrl/headers/query/timeout.
 */
internal class ConfiguredKoogHttpClient(
    private val delegate: KoogHttpClient,
    private val baseUrl: String,
    private val headers: Map<String, String>,
    private val queryParameters: Map<String, String>,
    internal val requestTimeoutMillis: Long,
    internal val proxy: ProxyConfig = ProxyConfig.DEFAULT,
) : KoogHttpClient by delegate {

    override suspend fun <R : Any> get(
        path: String,
        responseType: kotlin.reflect.KClass<R>,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): R = withTimeout(requestTimeoutMillis) {
        delegate.get(
            path = resolvePath(path),
            responseType = responseType,
            parameters = mergeQuery(parameters),
            headers = mergeHeaders(this@ConfiguredKoogHttpClient.headers, headers),
        )
    }

    override suspend fun <T : Any, R : Any> post(
        path: String,
        requestBody: T,
        requestBodyType: kotlin.reflect.KClass<T>,
        responseType: kotlin.reflect.KClass<R>,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): R = withTimeout(requestTimeoutMillis) {
        delegate.post(
            path = resolvePath(path),
            requestBody = requestBody,
            requestBodyType = requestBodyType,
            responseType = responseType,
            parameters = mergeQuery(parameters),
            headers = mergeHeaders(this@ConfiguredKoogHttpClient.headers, headers),
        )
    }

    override fun <T : Any, R : Any, O : Any> sse(
        path: String,
        requestBody: T,
        requestBodyType: kotlin.reflect.KClass<T>,
        dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R,
        processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): Flow<O> = flow {
        withTimeout(requestTimeoutMillis) {
            emitAll(
                delegate.sse(
                    path = resolvePath(path),
                    requestBody = requestBody,
                    requestBodyType = requestBodyType,
                    dataFilter = dataFilter,
                    decodeStreamingResponse = decodeStreamingResponse,
                    processStreamingChunk = processStreamingChunk,
                    parameters = mergeQuery(parameters),
                    headers = mergeHeaders(this@ConfiguredKoogHttpClient.headers, headers),
                )
            )
        }
    }

    override fun <T : Any> lines(
        path: String,
        requestBody: T,
        requestBodyType: kotlin.reflect.KClass<T>,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): Flow<String> = flow {
        withTimeout(requestTimeoutMillis) {
            emitAll(
                delegate.lines(
                    path = resolvePath(path),
                    requestBody = requestBody,
                    requestBodyType = requestBodyType,
                    parameters = mergeQuery(parameters),
                    headers = mergeHeaders(this@ConfiguredKoogHttpClient.headers, headers),
                )
            )
        }
    }

    private fun resolvePath(path: String): String {
        if (URI.create(path).isAbsolute || baseUrl.isBlank()) return path
        return "${baseUrl.trimEnd('/')}/${path.trimStart('/')}"
    }

    private fun mergeQuery(parameters: Map<String, String>): Map<String, String> =
        queryParameters + parameters
}
