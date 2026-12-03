package com.scoopai.tools.llm

import ai.koog.http.client.KoogHttpClient
import com.scoopai.tools.http.ProxyConfig
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProxiedKoogHttpClientFactoryTest {

    private data class Seen(
        val path: String,
        val query: String,
        val header: String?,
        val method: String,
    )

    private fun stub(handler: (String) -> String): Pair<HttpServer, AtomicReference<Seen>> {
        val seen = AtomicReference<Seen>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            seen.set(
                Seen(
                    path = exchange.requestURI.path,
                    query = exchange.requestURI.query ?: "",
                    header = exchange.requestHeaders.getFirst("X-A"),
                    method = exchange.requestMethod,
                )
            )
            val body = handler(exchange.requestURI.path).toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        return server to seen
    }

    @Test
    fun `factory re-applies baseUrl headers query and timeout`() = runBlocking {
        val (server, seen) = stub { "\"ok\"" }
        try {
            val factory = ProxiedKoogHttpClientFactory(ProxyConfig.Direct)
            val client: KoogHttpClient = factory.create(
                clientName = "stub-client",
                baseUrl = "http://127.0.0.1:${server.address.port}/api",
                headers = mapOf("X-A" to "1"),
                queryParameters = mapOf("default" to "yes"),
                requestTimeoutMillis = 5000,
                connectTimeoutMillis = 5000,
                socketTimeoutMillis = 5000,
                json = Json,
            )
            assertEquals("stub-client", client.clientName)
            assertEquals("\"ok\"", client.post("v1/x", "{}", String::class, String::class, mapOf("extra" to "2")))
            val request = seen.get()
            assertEquals("/api/v1/x", request.path)
            assertEquals("default=yes&extra=2", request.query)
            assertEquals("1", request.header)
            assertEquals("POST", request.method)
            assertTrue(client is ConfiguredKoogHttpClient)
            assertEquals(5000L, (client as ConfiguredKoogHttpClient).requestTimeoutMillis)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `factory uses the proxy for requests`() = runBlocking {
        val (proxyStub, seen) = stub { "\"via-proxy\"" }
        try {
            val factory = ProxiedKoogHttpClientFactory(
                ProxyConfig.Custom("127.0.0.1", proxyStub.address.port),
            )
            val client = factory.create(
                clientName = "proxied",
                baseUrl = "http://example.invalid",
                json = Json,
            )
            assertEquals(
                "\"via-proxy\"",
                client.get(path = "x", responseType = String::class, parameters = emptyMap(), headers = emptyMap()),
            )
            assertNotNull(seen.get())
            assertEquals("/x", seen.get().path)
            assertEquals("", seen.get().query)
        } finally {
            proxyStub.stop(0)
        }
    }
}
