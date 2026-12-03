package com.scoopai.tools.http

import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/** Single seam for every JDK HttpClient created by the engine. Named HttpClients to avoid clashing with java.net.http.HttpClient. */
public object HttpClients {
    /** Build the engine's standard client with a selector and authenticator derived from [proxy]. */
    public fun create(
        proxy: ProxyConfig = ProxyConfig.DEFAULT,
        connectTimeout: Duration = Duration.ofSeconds(30),
        followRedirects: HttpClient.Redirect = HttpClient.Redirect.NORMAL,
    ): HttpClient {
        val builder = HttpClient.newBuilder()
            .followRedirects(followRedirects)
            .connectTimeout(connectTimeout)
            .proxy(proxySelectorFor(proxy))
        authenticatorFor(proxy)?.let(builder::authenticator)
        return builder.build()
    }

    /** The selector that [create] installs, exposed for tests and for wrapper clients. */
    public fun proxySelectorFor(proxy: ProxyConfig): ProxySelector = when (proxy) {
        ProxyConfig.Direct -> DirectProxySelector
        ProxyConfig.System -> ProxySelector.getDefault() ?: DirectProxySelector
        is ProxyConfig.Custom -> CustomProxySelector(proxy)
    }

    /** Credentials are kept in the authenticator closure, never in a URL or proxy address. */
    public fun authenticatorFor(proxy: ProxyConfig): Authenticator? = when {
        proxy is ProxyConfig.Custom && !proxy.username.isNullOrBlank() -> object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                if (requestorType != RequestorType.PROXY) return null
                if (!getRequestingHost().equals(proxy.host, ignoreCase = true)) return null
                if (getRequestingPort() != proxy.port) return null
                return PasswordAuthentication(proxy.username, (proxy.password ?: "").toCharArray())
            }
        }
        else -> null
    }

    private object DirectProxySelector : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(Proxy.NO_PROXY)
        override fun connectFailed(uri: URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) = Unit
    }

    private class CustomProxySelector(private val config: ProxyConfig.Custom) : ProxySelector() {
        private val proxy = Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(config.host, config.port),
        )

        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host
            if (host != null && config.nonProxyHosts.any { matches(host, it) }) {
                return listOf(Proxy.NO_PROXY)
            }
            return listOf(proxy)
        }

        override fun connectFailed(uri: URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) = Unit

        private fun matches(host: String, pattern: String): Boolean {
            val regex = pattern.trim().replace(".", "\\.").replace("*", ".*")
            return Regex(regex, RegexOption.IGNORE_CASE).matches(host)
        }
    }
}
