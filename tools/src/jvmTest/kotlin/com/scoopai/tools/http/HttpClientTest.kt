package com.scoopai.tools.http

import com.sun.net.httpserver.HttpServer
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HttpClientTest {

    @Test
    fun `Direct selector returns NO_PROXY for every scheme`() {
        val selector = HttpClients.proxySelectorFor(ProxyConfig.Direct)
        for (scheme in listOf("http", "https")) {
            assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("$scheme://api.github.com/x")))
        }
    }

    @Test
    fun `Custom selector returns an HTTP proxy`() {
        val proxies = HttpClients.proxySelectorFor(ProxyConfig.Custom("127.0.0.1", 1081))
            .select(URI("https://api.github.com/x"))
        assertEquals(1, proxies.size)
        assertEquals(Proxy.Type.HTTP, proxies.single().type())
        val address = proxies.single().address() as InetSocketAddress
        assertEquals("127.0.0.1", address.hostString)
        assertEquals(1081, address.port)
    }

    @Test
    fun `Custom selector honors nonProxyHosts`() {
        val config = ProxyConfig.Custom(
            host = "h",
            port = 1,
            nonProxyHosts = listOf("localhost", "*.corp"),
        )
        val selector = HttpClients.proxySelectorFor(config)
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost/x")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://a.corp/x")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("http://api.github.com/x")).single().type())
    }

    @Test
    fun `System selector is the JDK default instance`() {
        assertSame(ProxySelector.getDefault(), HttpClients.proxySelectorFor(ProxyConfig.System))
    }

    @Test
    fun `authenticator is null without credentials`() {
        assertNull(HttpClients.authenticatorFor(ProxyConfig.Direct))
        assertNull(HttpClients.authenticatorFor(ProxyConfig.System))
        assertNull(HttpClients.authenticatorFor(ProxyConfig.Custom("h", 1)))
    }

    @Test
    fun `authenticator answers only for its proxy`() {
        val authenticator = HttpClients.authenticatorFor(ProxyConfig.Custom("h", 1081, "u", "p"))
            ?: error("expected an authenticator")
        val proxyAuth = authenticator.requestPasswordAuthenticationInstance(
            "h", null, 1081, "http", "proxy", "Basic", null, Authenticator.RequestorType.PROXY,
        )
        assertEquals("u", proxyAuth.userName)
        assertEquals("p", proxyAuth.password.concatToString())

        assertNull(
            authenticator.requestPasswordAuthenticationInstance(
                "h", null, 1081, "http", "proxy", "Basic", null, Authenticator.RequestorType.SERVER,
            )
        )
        assertNull(
            authenticator.requestPasswordAuthenticationInstance(
                "other", null, 1081, "http", "proxy", "Basic", null, Authenticator.RequestorType.PROXY,
            )
        )
    }

    @Test
    fun `create routes requests through the configured proxy`() {
        val seenUri = AtomicReference<String>()
        val proxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        proxy.createContext("/") { exchange ->
            seenUri.set(exchange.requestURI.toString())
            val body = "proxied".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        proxy.start()
        try {
            val client = HttpClients.create(
                ProxyConfig.Custom("127.0.0.1", proxy.address.port),
                Duration.ofSeconds(5),
            )
            val response = client.send(
                HttpRequest.newBuilder(URI("http://example.invalid/x"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, response.statusCode())
            assertEquals("proxied", response.body())
            assertEquals("http://example.invalid/x", seenUri.get())
        } finally {
            proxy.stop(0)
        }
    }

    @Test
    fun `create with Direct bypasses a local fake proxy`() {
        val proxyHits = AtomicReference(0)
        val fakeProxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fakeProxy.createContext("/") { exchange ->
            proxyHits.set(proxyHits.get() + 1)
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        fakeProxy.start()
        val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        target.createContext("/") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        target.start()
        try {
            val client = HttpClients.create(ProxyConfig.Direct, Duration.ofSeconds(5))
            val response = client.send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${target.address.port}/direct"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.discarding(),
            )
            assertEquals(200, response.statusCode())
            assertEquals(0, proxyHits.get())
        } finally {
            target.stop(0)
            fakeProxy.stop(0)
        }
    }

    @Test
    fun `create honors the requested redirect policy`() {
        assertTrue(
            HttpClients.create(followRedirects = HttpClient.Redirect.NEVER).followRedirects()
                == HttpClient.Redirect.NEVER
        )
    }
}
