package com.scoopai.tools

import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.reflect.ToolFromCallable
import com.scoopai.core.ScoopManifestGenerator
import com.scoopai.tools.http.ProxyConfig
import com.scoopai.tools.http.RetryingHttpClient
import com.scoopai.tools.interaction.SafeAskUser
import com.scoopai.tools.web.JdkHttpWebFetcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DefaultScoopAiFactoryProxyTest {

    @AfterEach
    fun tearDown() {
        SafeAskUser.nonInteractiveOverride = null
        DefaultToolRegistryFactory.cleanup()
    }

    private fun createGenerator(proxy: ProxyConfig? = null): ScoopManifestGenerator =
        DefaultScoopAiFactory.createGenerator(
            ScoopAiConfig(
                provider = "openai-compatible",
                apiKey = "sk",
                baseUrl = "http://127.0.0.1:1",
                proxy = proxy,
            )
        )

    private fun registryOf(generator: ScoopManifestGenerator): ToolRegistry {
        val field = generator.javaClass.getDeclaredField("toolRegistry")
        field.isAccessible = true
        return field.get(generator) as ToolRegistry
    }

    private fun toolSetOf(registry: ToolRegistry, toolName: String, type: Class<*>): Any {
        val tool = registry.tools.first { it.name == toolName }
        assertTrue(tool is ToolFromCallable<*>)
        val thisRef = (tool as ToolFromCallable<*>).thisRef
        assertTrue(type.isInstance(thisRef))
        return thisRef!!
    }

    private fun webFetcherProxy(generator: ScoopManifestGenerator): ProxyConfig =
        (toolSetOf(registryOf(generator), "resolveRedirect", JdkHttpWebFetcher::class.java) as JdkHttpWebFetcher).proxy

    private fun githubProxy(generator: ScoopManifestGenerator): ProxyConfig =
        githubProxyFromRegistry(registryOf(generator))

    private fun githubProxyFromRegistry(registry: ToolRegistry): ProxyConfig {
        val api = toolSetOf(registry, "fetchLatestRelease", com.scoopai.tools.github.JdkHttpGitHubApi::class.java)
        val field = api.javaClass.getDeclaredField("httpClient")
        field.isAccessible = true
        return (field.get(api) as RetryingHttpClient).proxy
    }

    @Test
    fun `config proxy reaches the registry web fetcher`() {
        val config = ProxyConfig.Custom("127.0.0.1", 1081, "u", "p")
        assertEquals(config, webFetcherProxy(createGenerator(config)))
    }

    @Test
    fun `default config proxy is System in the registry web fetcher`() {
        assertEquals(ProxyConfig.System, webFetcherProxy(createGenerator()))
    }

    @Test
    fun `Direct proxy creates a generator without network`() {
        assertNotNull(createGenerator(ProxyConfig.Direct))
    }

    @Test
    fun `registry factory defaults honor an explicit proxy`() {
        val config = ProxyConfig.Custom("127.0.0.1", 1081)
        val registry = DefaultToolRegistryFactory.create(proxy = config)
        assertEquals(
            config,
            (toolSetOf(registry, "resolveRedirect", JdkHttpWebFetcher::class.java) as JdkHttpWebFetcher).proxy,
        )
        assertEquals(config, githubProxyFromRegistry(registry))
        assertEquals(config, DefaultToolRegistryFactory.getCacheManager()!!.proxy)
    }

    @Test
    fun `custom proxy reaches cache and github clients`() {
        val config = ProxyConfig.Custom("127.0.0.1", 1081)
        val generator = createGenerator(config)
        assertEquals(config, DefaultToolRegistryFactory.getCacheManager()!!.proxy)
        assertEquals(config, githubProxy(generator))
    }
}
