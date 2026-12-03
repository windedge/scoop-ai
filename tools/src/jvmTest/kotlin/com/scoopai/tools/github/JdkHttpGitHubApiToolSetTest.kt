package com.scoopai.tools.github

import ai.koog.agents.core.tools.reflect.ToolSet
import ai.koog.agents.core.tools.reflect.asTools
import com.scoopai.tools.archive.ZipArchiveInspector
import com.scoopai.tools.cache.ScoopCacheManager
import com.scoopai.tools.hash.StreamingHashComputer
import com.scoopai.tools.manifest.FileManifestIo
import com.scoopai.tools.web.JdkHttpWebFetcher
import org.junit.jupiter.api.Test
import kotlin.reflect.KFunction
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JdkHttpGitHubApiToolSetTest {

    // Kotlin 2.3 dropped the public KCallable.isInline property, so read the flag from the reflection implementation.
    private fun KFunction<*>.isInlineFunction(): Boolean =
        javaClass.getMethod("isInline").invoke(this) as Boolean

    @Test
    fun `JdkHttpGitHubApi exposes all six annotated tools`() {
        val api = JdkHttpGitHubApi()

        val toolNames = api.asTools().map { it.name }.toSet()

        assertEquals(
            setOf(
                "parseGitHubUrl",
                "fetchRepoInfo",
                "fetchLatestRelease",
                "fetchAllReleases",
                "listReleaseAssets",
                "fetchFileContent",
            ),
            toolNames,
        )
    }

    @Test
    fun `every ToolSet implementation in tools module has no inline member`() {
        val cache = ScoopCacheManager(keepCache = false)
        val toolSets = listOf<ToolSet>(
            JdkHttpGitHubApi(),
            JdkHttpWebFetcher(),
            StreamingHashComputer(cache),
            ZipArchiveInspector(cache),
            FileManifestIo(),
        )

        toolSets.forEach { toolSet ->
            val className = toolSet::class.simpleName
            val inlineMembers = toolSet::class.members
                .filterIsInstance<KFunction<*>>()
                .filter { it.isInlineFunction() }
                .map { it.name }
            assertTrue(
                inlineMembers.isEmpty(),
                "$className must not declare inline members, found: $inlineMembers",
            )
            assertTrue(
                toolSet::class.asTools(thisRef = toolSet).isNotEmpty(),
                "$className must expose at least one tool",
            )
        }
    }
}
