package com.scoopai.core

import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.annotations.InternalAgentToolsApi
import ai.koog.agents.ext.agent.FinishTool
import ai.koog.agents.testing.tools.getMockExecutor
import com.scoopai.core.agent.AnalyzeOutput
import com.scoopai.core.agent.AnalyzeStatus
import com.scoopai.core.agent.ResearchStatus
import com.scoopai.core.agent.AssetEntry
import com.scoopai.core.agent.FinalizePayload
import com.scoopai.core.agent.ResearchOutput
import com.scoopai.core.agent.WindowsAsset
import com.scoopai.core.agent.normalizeManifest
import com.scoopai.core.agent.formatManifestJson
import com.scoopai.core.observer.GenerationObserver
import com.scoopai.core.tools.api.ManifestIo
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.JSONLiteral
import ai.koog.serialization.JSONObject
import ai.koog.serialization.typeToken
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertContentEquals

class ScoopManifestGeneratorMockTest {

    @OptIn(InternalAgentToolsApi::class)
    private val researchFinishTool = FinishTool<ResearchOutput>(typeToken<ResearchOutput>())

    @OptIn(InternalAgentToolsApi::class)
    private val analyzeFinishTool = FinishTool<AnalyzeOutput>(typeToken<AnalyzeOutput>())

    @OptIn(InternalAgentToolsApi::class)
    private val generateFinishTool = FinishTool<String>(typeToken<String>())

    private val lenientFinishTool = com.scoopai.core.agent.LenientStringFinishTool()

    @Test
    fun `suggestedAppName is populated when research provides it`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "ggml-org/llama.cpp",
            version = "b9264",
            suggested_app_name = "llama-cpp-sycl",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://example.com/llama-sycl.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://example.com/llama-sycl.zip",
                    hash = "abc123"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"b9264","architecture":{"64bit":{"url":"https://example.com/llama-sycl.zip","hash":"abc123"}},"bin":["llama-cli.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/ggml-org/llama.cpp")

        assertEquals("llama-cpp-sycl", result.suggestedAppName)
        assertTrue(result.manifest.contains("b9264"), "Result should contain version, got: $result")
    }


    @Test
    fun `full 3-phase flow with mock tool calls`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.manifest.contains("10.2.0"), "Result should contain version, got: $result")
        assertTrue(result.manifest.contains("fd.exe"), "Result should contain bin entry, got: $result")
    }

    @Test
    fun `no Windows assets early-finishes via checkNoWindows branch`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.NO_WINDOWS_ASSETS,
            project = "linux-only/tool",
            alternatives = "Consider using WSL or a Linux VM."
        )

        val promptExecutor = getMockExecutor {
            // Only research phase; analyze/generate are skipped by checkNoWindows → finishNoAssets branch
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 30,
        )

        val result = generator.generate("https://github.com/linux-only/tool")

        assertTrue(result.noAssets, "Should have noAssets=true")
        assertTrue(result.manifest.isBlank(), "Should return empty manifest, got: ${result.manifest}")
    }

    // =========================================================================
    // onPhase callback tests
    // =========================================================================

    @Test
    fun `onPhase callback is invoked for each phase in mock flow`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            onPhase = { name -> phases.add(name) },
        )

        generator.generate("https://github.com/sharkdp/fd")

        assertContentEquals(listOf("research", "analyze", "generate", "verify"), phases)
    }

    @Test
    fun `onPhase callback defaults to null without crashing`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            // onPhase defaults to null
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.manifest.contains("10.2.0"), "Should produce manifest normally without onPhase")
    }

    // =========================================================================
    // Token usage tracking tests
    // =========================================================================

    @Test
    fun `ManifestResult tokenUsage is populated in mock flow`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        // Token usage should be present (even if 0 due to mock not providing token counts)
        assertNotNull(result.tokenUsage)
        assertEquals(0L, result.tokenUsage!!.totalInputTokens)
        assertEquals(0L, result.tokenUsage!!.totalOutputTokens)
    }

    // =========================================================================
    // T-3.09: ManifestResult.stages population
    // =========================================================================

    @Test
    fun `ManifestResult stages has 3 entries in full mock flow`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertEquals(4, result.stages.size, "Should have 4 stages (research, analyze, generate, verify)")
        assertEquals("research", result.stages[0].phaseName)
        assertEquals("analyze", result.stages[1].phaseName)
        assertEquals("generate", result.stages[2].phaseName)
        assertEquals("verify", result.stages[3].phaseName, "Verify stage should be present")
        result.stages.forEach { stage ->
            assertTrue(stage.durationMs >= 0, "durationMs should be non-negative")
            assertTrue(stage.inputTokens >= 0, "inputTokens should be non-negative")
            assertTrue(stage.outputTokens >= 0, "outputTokens should be non-negative")
        }
    }

    // =========================================================================
    // Review stage token tracking
    // =========================================================================

    @Test
    fun `review stage records tokens when review agent is called`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        // Verify stage exists with non-negative token counts. The review agent's
        // LLM calls are recorded under the verify stage (architecture proposal 4.6:
        // the review sub-phase is folded into the verify phase statistics).
        val verifyStage = result.stages.find { it.phaseName == "verify" }
        assertNotNull(verifyStage, "Should have a verify stage")
        assertTrue(verifyStage!!.inputTokens >= 0, "verify inputTokens should be non-negative")
        assertTrue(verifyStage.outputTokens >= 0, "verify outputTokens should be non-negative")
    }

    @Test
    fun `no Windows assets flow has 1 stage`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.NO_WINDOWS_ASSETS,
            project = "linux-only/tool",
            alternatives = "Consider using WSL or a Linux VM."
        )

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 30,
        )

        val result = generator.generate("https://github.com/linux-only/tool")

        assertEquals(1, result.stages.size, "Should have 1 stage (research only)")
        assertEquals("research", result.stages[0].phaseName)
    }

    @Test
    fun `checkpoint resume from ANALYZE skips research and resolves the node path against the live strategy`() = runBlocking {
        // End-to-end proof of the checkpoint-resume contract: the node path built by
        // CheckpointResume (strategy/phase/finalizeTask) must resolve inside the real
        // strategy graph at runtime. Regression: it used to embed the stale strategy
        // name "scoop_manifest_v3" and fail with "Node ... not found".
        val dir = createTempDir()
        try {
            val artifacts = com.scoopai.core.artifacts.RunArtifacts(
                runId = "resume-analyze-e2e",
                baseDir = dir.path,
            )
            val researchResult = ResearchOutput(
                status = ResearchStatus.OK,
                project = "sharkdp/fd",
                version = "10.2.0",
                suggested_app_name = "fd",
                windows_assets = listOf(
                    WindowsAsset(
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        architecture = "64bit",
                        asset_type = "zip",
                        source = "release_api"
                    )
                )
            )
            val analyzeResult = AnalyzeOutput(
                status = AnalyzeStatus.OK,
                strategy = "portable_zip",
                entries = listOf(
                    AssetEntry(
                        architecture = "64bit",
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        hash = "abc123",
                        extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                    )
                ),
                bin = emptyList()
            )
            val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""
            val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

            // ── Pass 1: full generation writes research/analyze artifacts ──
            val executor1 = getMockExecutor {
                mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
                mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
                mockLLMAnswer("").asDefaultResponse
            }
            val generator1 = ScoopManifestGenerator(
                promptExecutor = executor1,
                model = model,
                toolRegistry = ToolRegistry {},
                maxIterations = 50,
                artifacts = com.scoopai.core.artifacts.SensitiveArtifactWriter(artifacts) { it },
            )
            val result1 = generator1.generate("https://github.com/sharkdp/fd")
            assertTrue(result1.manifest.contains("fd.exe"), "Pass 1 must succeed before resuming")

            // ── Pass 2: resume from ANALYZE. Research must be skipped: the mock only
            // serves analyze/generate/review prompts, and any accidental research LLM
            // call falls through to the empty default and fails the subgraph. ──
            val phases = mutableListOf<String>()
            val executor2 = getMockExecutor {
                mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
                mockLLMAnswer("").asDefaultResponse
            }
            val generator2 = ScoopManifestGenerator(
                promptExecutor = executor2,
                model = model,
                toolRegistry = ToolRegistry {},
                maxIterations = 50,
                onPhase = { name -> phases.add(name) },
            )
            val runDir = java.io.File(dir, ".scoopai/runs/resume-analyze-e2e")
            val resumeData = com.scoopai.core.artifacts.CheckpointResume(runDir)
                .loadResumePoint(com.scoopai.core.artifacts.CheckpointResume.ResumeStage.ANALYZE)
            assertNotNull(resumeData, "research.json artifact must produce a resume point")

            val result2 = generator2.generate(
                "https://github.com/sharkdp/fd",
                resumeData = resumeData,
            )

            // The resumed run must reach generate + verify without a research phase.
            assertTrue(result2.manifest.contains("fd.exe"), "Resumed run must still produce the manifest")
            assertEquals(
                listOf("analyze", "generate", "verify"),
                phases,
                "Resumed from ANALYZE must skip research and run analyze/generate/verify",
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `RunArtifacts directory is created on success in mock flow`() = runBlocking {
        val dir = createTempDir()
        try {
            val artifacts = com.scoopai.core.artifacts.RunArtifacts(
                runId = "stages-ok",
                baseDir = dir.path,
            )
            val researchResult = ResearchOutput(
                status = ResearchStatus.OK,
                project = "sharkdp/fd",
                version = "10.2.0",
                windows_assets = listOf(
                    WindowsAsset(
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        architecture = "64bit",
                        asset_type = "zip",
                        source = "release_api"
                    )
                )
            )
            val analyzeResult = AnalyzeOutput(
                status = AnalyzeStatus.OK,
                strategy = "portable_zip",
                entries = listOf(
                    AssetEntry(
                        architecture = "64bit",
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        hash = "abc123",
                        extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                    )
                ),
                bin = emptyList()
            )
            val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

            val promptExecutor = getMockExecutor {
                mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
                mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
                mockLLMAnswer("").asDefaultResponse
            }

            val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

            val generator = ScoopManifestGenerator(
                promptExecutor = promptExecutor,
                model = model,
                toolRegistry = ToolRegistry {},
                maxIterations = 50,
                artifacts = com.scoopai.core.artifacts.SensitiveArtifactWriter(artifacts) { it },
            )

            generator.generate("https://github.com/sharkdp/fd")

            val base = java.io.File(dir, ".scoopai/runs/stages-ok")
            assertTrue(java.io.File(base, "research.json").exists(), "research.json should exist")
            assertTrue(java.io.File(base, "analyze.json").exists(), "analyze.json should exist")
            assertTrue(java.io.File(base, "generate.json").exists(), "generate.json should exist")
            assertTrue(java.io.File(base, "done.marker").exists(), "done.marker should exist on success")
        } finally {
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // T-3.11: observer.reset() prevents stage accumulation
    // =========================================================================

    @Test
    fun `observer reset prevents stage accumulation when generator is reused`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val sharedObserver = GenerationObserver()
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        // First run with generator 1
        val executor1 = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }
        val generator1 = ScoopManifestGenerator(
            promptExecutor = executor1,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            observer = sharedObserver,
        )
        val result1 = generator1.generate("https://github.com/sharkdp/fd")
        assertEquals(4, result1.stages.size, "first run should produce 4 stages (research, analyze, generate, verify)")

        // Second run with generator 2 sharing the same observer
        val executor2 = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }
        val generator2 = ScoopManifestGenerator(
            promptExecutor = executor2,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            observer = sharedObserver,
        )
        val result2 = generator2.generate("https://github.com/sharkdp/fd")
        assertEquals(4, result2.stages.size, "second run should also produce 4 stages, not accumulated")    }

    // =========================================================================
    // T-3.11: assist phase onPhaseOutput (missing invoke)
    // =========================================================================

    /**
     * PromptExecutor that records the last-message text of every LLM call and
     * delegates matching to a wrapped MockPromptExecutor. The review agent shares
     * the outer agent's executor, so recording here captures the review prompts.
     */
    private class RecordingExecutor(
        private val delegate: ai.koog.prompt.executor.model.PromptExecutor,
    ) : ai.koog.prompt.executor.model.PromptExecutor() {
        val lastMessageTexts = mutableListOf<String>()

        override suspend fun execute(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
            tools: List<ai.koog.agents.core.tools.ToolDescriptor>,
        ): ai.koog.prompt.message.Message.Assistant {
            val last = prompt.messages.lastOrNull()
            if (last != null) lastMessageTexts.add(last.textContent())
            return delegate.execute(prompt, model, tools)
        }

        override fun executeStreaming(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
            tools: List<ai.koog.agents.core.tools.ToolDescriptor>,
        ) = delegate.executeStreaming(prompt, model, tools)

        override suspend fun moderate(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
        ) = delegate.moderate(prompt, model)

        override fun close() {
            delegate.close()
        }
    }

    /** ScoopVerifier fake: first install fails, later ones succeed; records inputs. */
    private class FlakyScoopVerifier : com.scoopai.core.tools.api.ScoopVerifier {
        val receivedManifests = mutableListOf<String>()
        private var calls = 0

        override suspend fun verifyInstall(manifestJson: String, appName: String): String {
            receivedManifests.add(manifestJson)
            calls++
            return if (calls == 1) {
                """{"success":false,"app_name":"$appName","exit_code":1,"output":"installer crash"}"""
            } else {
                """{"success":true,"app_name":"$appName","exit_code":0,"output":"ok"}"""
            }
        }
    }

    @Test
    fun `review retests install after a failed install when the review agent has verify_install`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val fakeVerifier = FlakyScoopVerifier()
        val reviewTool = com.scoopai.core.agent.VerifyInstallTool(fakeVerifier) { error("unused in mock matching") }

        val approvedReview = """{"approved":true,"issues":[],"summary":"Install retest passed."}"""
        val failureReview = """{"approved":false,"issues":[{"severity":"error","field":"install","message":"Install failed with exit code 1."}],"summary":"1 error found"}"""

        val delegate = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // Review round 1, LLM call 1: the user message is exactly the raw manifest.
            mockLLMToolCall(reviewTool, com.scoopai.core.agent.VerifyInstallArgs(reason = "checking install")) onRequestEquals manifestJson
            // Review round 2, LLM call 1: the user message carries the retest note.
            mockLLMToolCall(reviewTool, com.scoopai.core.agent.VerifyInstallArgs(reason = "retest")) onRequestContains "[[NOTE]]"
            // Review LLM call 2: replies to the tool-result message.
            mockLLMAnswer(failureReview) onCondition { it.contains("\"success\":false") }
            mockLLMAnswer(approvedReview) onCondition { it.contains("\"success\":true") }
            mockLLMAnswer("").asDefaultResponse
        }
        val executor = RecordingExecutor(delegate)

        val generator = ScoopManifestGenerator(
            promptExecutor = executor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            scoopVerifier = fakeVerifier,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        // The run must succeed through the second review round.
        assertTrue(result.manifest.contains("fd.exe"), "run must finish with the manifest, got: $result")
        assertEquals(2, fakeVerifier.receivedManifests.size, "verify_install must run twice: initial test plus retest")

        // Round 1 saw the raw manifest; round 2 saw the NOTE-prefixed manifest.
        assertTrue(
            executor.lastMessageTexts.any { it.contains("[[NOTE]]") },
            "the review agent must receive a NOTE-prefixed manifest after a failed install",
        )
        val noteIdx = executor.lastMessageTexts.indexOfFirst { it.contains("[[NOTE]]") }
        assertTrue(
            executor.lastMessageTexts.subList(0, noteIdx).none { it.contains("[[NOTE]]") },
            "the NOTE must first appear in the second review round, got: ${executor.lastMessageTexts}",
        )
        assertEquals(
            manifestJson,
            executor.lastMessageTexts[noteIdx - 1],
            "the round-1 review prompt must be exactly the raw manifest",
        )

        // The verifier installs the RAW manifest; the NOTE is review-prompt only.
        assertTrue(
            fakeVerifier.receivedManifests.none { it.contains("[[NOTE]]") },
            "verify_install must receive the raw manifest without the NOTE marker",
        )
        // Final explanation comes from the generate round, not from any review reply.
        assertNotNull(result.explanation, "a successful generate round must leave an explanation")
    }

    @Test
    fun `repair phase output is written to artifacts when verify fails`() = runBlocking {
        val dir = createTempDir()
        try {
            val runArtifacts = com.scoopai.core.artifacts.RunArtifacts(
                runId = "refine-output-test",
                baseDir = dir.path,
            )
            val sensitiveWriter = com.scoopai.core.artifacts.SensitiveArtifactWriter(runArtifacts) { it }

            val researchResult = ResearchOutput(
                status = ResearchStatus.OK,
                project = "sharkdp/fd",
                version = "10.2.0",
                windows_assets = listOf(
                    WindowsAsset(
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        architecture = "64bit",
                        asset_type = "zip",
                        source = "release_api"
                    )
                )
            )
            val analyzeResult = AnalyzeOutput(
                status = AnalyzeStatus.OK,
                strategy = "portable_zip",
                entries = listOf(
                    AssetEntry(
                        architecture = "64bit",
                        url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                        hash = "abc123",
                        extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                    )
                ),
                bin = emptyList()
            )
            val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

            // Mock ManifestIo that returns validation errors to trigger repair
            val mockManifestIo = object : ManifestIo {
                override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
                override fun write(json: String?, path: String?) = ""
                override fun read(path: String?) = ""
            }

            val promptExecutor = getMockExecutor {
                mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
                mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
                mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "Issues to Fix"
                mockLLMAnswer("").asDefaultResponse
            }

            val generator = ScoopManifestGenerator(
                promptExecutor = promptExecutor,
                model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
                toolRegistry = ToolRegistry {},
                maxIterations = 200,
                manifestIo = mockManifestIo,
                artifacts = sensitiveWriter,
            )

            // Generate will trigger repair (up to 3 retries) then exhaust
            generator.generate("https://github.com/sharkdp/fd")

            val base = java.io.File(dir, ".scoopai/runs/refine-output-test")
            assertTrue(java.io.File(base, "repair.json").exists(), "repair.json should exist when verify triggers repair")
            // Other phase files should still exist
            assertTrue(java.io.File(base, "research.json").exists())
            assertTrue(java.io.File(base, "analyze.json").exists())
            assertTrue(java.io.File(base, "generate.json").exists())
            // error.txt should be written (since the run exhausted retries... actually it returns normally via exhausted path)
            // The error.txt is written only on exception, so it should NOT exist
        } finally {
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // Review fail-closed: an unparseable review result must NOT silently pass.
    // =========================================================================

    @Test
    fun `unparseable review result triggers repair instead of silently passing`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // Review agent receives the bare manifest JSON as its last message;
            // it returns narrative garbage (no parseable JSON): fail-closed, so
            // verify fails and the run must go through the repair loop.
            mockLLMAnswer("This manifest looks perfectly fine to me!") onCondition { text -> text.trim().startsWith("{") }
            // Repair repairs (returns the same manifest), but review keeps failing,
            // so the loop runs to exhaustion.
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            onPhase = { name -> phases.add(name) },
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        // Must NOT silently pass: the run iterates through repair...
        assertTrue("repair" in phases, "unparseable review should drive the repair loop, phases=$phases")
        // ...and exhausts retries with the review issue surfaced.
        assertTrue(result.exhausted, "exhausted should be true after repair gives up")
        assertTrue(
            result.issues.any { it.contains("Semantic review returned an unparseable or unexpected result") },
            "issues should carry the unparseable-review error, got: ${result.issues}"
        )
    }

    // =========================================================================
    // Storage key refactoring verification (S5 batch 2)
    // =========================================================================

    @Test
    fun `storage-backed state propagates researchData analyzeData suggestedAppName and finalManifest correctly`() = runBlocking {
        // Verifies that the 4 storage keys (research_data, analyze_data, suggested_app_name, final_manifest)
        // correctly propagate values across phases in the strategy.
        // This test validates the S5 batch 2 refactoring: var -> storage key.
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            suggested_app_name = "fd",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        // Verify storage-backed suggestedAppNameKey was populated
        assertEquals("fd", result.suggestedAppName, "suggestedAppName should propagate via storage")
        // Verify storage-backed finalManifestKey was populated and extractJsonBlock works
        assertTrue(result.manifest.contains("10.2.0"), "manifest should contain version (storage-backed finalManifestKey)")
        assertTrue(result.manifest.contains("fd.exe"), "manifest should contain bin entry (storage-backed)")
        assertTrue(result.manifest.isNotBlank(), "manifest should not be blank (buildFinalResult via storage)")
    }

    // =========================================================================
    // phaseOutputListener: in-memory phase output callback (0.1.5)
    // =========================================================================

    @Test
    fun `phaseOutputListener is invoked once per phase with parseable research json`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            suggested_app_name = "fd",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val captured = mutableMapOf<String, String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            phaseOutputListener = { phase, out -> captured[phase] = out },
        )

        generator.generate("https://github.com/sharkdp/fd")

        // research / analyze / generate each fired once; repair did not run.
        assertEquals("research", captured.keys.firstOrNull { it == "research" })
        assertEquals("analyze", captured.keys.firstOrNull { it == "analyze" })
        assertEquals("generate", captured.keys.firstOrNull { it == "generate" })
        assertEquals(setOf("research", "analyze", "generate"), captured.keys)

        // The research payload is raw, un-masked phase JSON decodeable to ResearchOutput.
        val researchJson = captured.getValue("research")
        val decoded = com.scoopai.core.agent.phaseJson
            .decodeFromString<ResearchOutput>(researchJson)
        assertEquals("sharkdp/fd", decoded.project)
        assertEquals("fd", decoded.suggested_app_name)
    }

    // =========================================================================
    // onToolActivity: real-time tool event callback (0.1.5)
    // =========================================================================

    private object DummyFetchRepoTool : ai.koog.agents.core.tools.SimpleTool<DummyFetchRepoTool.Args>(
        argsType = typeToken<DummyFetchRepoTool.Args>(),
        name = com.scoopai.core.agent.PhaseTools.FETCH_REPO_INFO,
        description = "Fetch repository info",
    ) {
        @Serializable
        data class Args(val repo: String)

        override suspend fun execute(args: Args): String = """{"name":"fd"}"""
    }

    @Test
    fun `onToolActivity callback captures Started and Completed events for tool calls`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            suggested_app_name = "fd",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""

        val activities = mutableListOf<ToolActivity>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(DummyFetchRepoTool, DummyFetchRepoTool.Args("sharkdp/fd")) onRequestContains "RESEARCH phase"
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains """{"name":"fd"}"""
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                !text.contains("GENERATE phase") && text.contains("extract_dir")
            }
            mockLLMAnswer("").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry {
                tool(DummyFetchRepoTool)
            },
            maxIterations = 50,
            onToolActivity = { activities.add(it) },
        )

        generator.generate("https://github.com/sharkdp/fd")

        assertTrue(activities.isNotEmpty(), "Tool activities should be recorded")
        val startedNames = activities.filterIsInstance<ToolActivity.Started>().map { it.toolName }
        val completedNames = activities.filterIsInstance<ToolActivity.Completed>().map { it.toolName }

        assertTrue(startedNames.contains(com.scoopai.core.agent.PhaseTools.FETCH_REPO_INFO), "Should record fetchRepoInfo Started, got $startedNames")
        assertTrue(completedNames.contains(com.scoopai.core.agent.PhaseTools.FETCH_REPO_INFO), "Should record fetchRepoInfo Completed, got $completedNames")

        val startedEvent = activities.filterIsInstance<ToolActivity.Started>().first { it.toolName == com.scoopai.core.agent.PhaseTools.FETCH_REPO_INFO }
        assertTrue(startedEvent.toolArgs.contains("sharkdp/fd"), "Started event should contain args")

        // Result is a mock-injected opaque string, so assert presence only.
        val completed = activities.filterIsInstance<ToolActivity.Completed>().firstOrNull { it.toolName == com.scoopai.core.agent.PhaseTools.FETCH_REPO_INFO }
        assertNotNull(completed, "Should record a fetchRepoInfo Completed event")
        assertTrue(completed.toolResult.isNotBlank(), "Completed event must carry a tool result")
    }

    @Test
    fun `assist modifies existing manifest and returns updated ManifestResult`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""

        val phases = mutableListOf<String>()
        val phaseOutputs = mutableListOf<Pair<String, String>>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            onPhase = { phases.add(it) },
            phaseOutputListener = { p, out -> phaseOutputs.add(p to out) },
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertEquals(listOf("assist", "verify"), phases, "Should only run assist and verify phases")
        val expectedManifest = formatManifestJson(normalizeManifest(refinedManifest))
        assertEquals(expectedManifest, result.manifest)
        assertEquals("initial-app", result.suggestedAppName)
        assertTrue(phaseOutputs.any { it.first == "assist" })
    }

    // =========================================================================
    // Phase activities: _meta.activities injected into the onPhaseOutput channel
    // =========================================================================

    @Test
    fun `generate onPhaseOutput injects _meta activities into the forwarded manifest`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val activities = listOf("Appended #/dl.7z for the NSIS installer", "Added autoupdate.hash from checksums.txt")

        var generateOutput: Pair<String, String>? = null
        var normalizedReceived: String? = null
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, activities = activities),
            ) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            phaseOutputListener = { p, out -> if (p == "generate") generateOutput = p to out },
            manifestIo = object : ManifestIo {
                override fun validate(json: String?): String {
                    normalizedReceived = json
                    return """{"valid":true,"errors":[]}"""
                }
                override fun write(json: String?, path: String?) = ""
                override fun read(path: String?) = ""
            },
        )

        generator.generate("https://github.com/sharkdp/fd")

        assertNotNull(generateOutput, "generate phase output must be forwarded")
        val forwarded = Json.parseToJsonElement(generateOutput.second).jsonObject
        val meta = forwarded["_meta"]!!.jsonObject
        val forwardedActivities = meta["activities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(activities, forwardedActivities, "forwarded generate output must carry _meta.activities")
        assertNotNull(forwarded["version"], "forwarded output must still be the manifest")
        // normalize/verify must receive the clean manifest, _meta only rides the event channel
        assertNotNull(normalizedReceived)
        assertNull(
            Json.parseToJsonElement(normalizedReceived!!).jsonObject["_meta"],
            "normalize/verify must receive the manifest without _meta",
        )
    }

    @Test
    fun `generate onPhaseOutput with null activities forwards the manifest without _meta`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()

        var generateOutput: Pair<String, String>? = null
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = manifestJson)) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            phaseOutputListener = { p, out -> if (p == "generate") generateOutput = p to out },
        )

        generator.generate("https://github.com/sharkdp/fd")

        assertNotNull(generateOutput, "generate phase output must be forwarded")
        assertNull(
            Json.parseToJsonElement(generateOutput.second).jsonObject["_meta"],
            "null activities must not inject a _meta key",
        )
    }

    @Test
    fun `assist onPhaseOutput injects _meta activities into the forwarded manifest`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val activities = listOf("Added the shortcuts entry for app.exe")

        var assistOutput: Pair<String, String>? = null
        var normalizedReceived: String? = null
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest, activities = activities)) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            phaseOutputListener = { p, out -> if (p == "assist") assistOutput = p to out },
            manifestIo = object : ManifestIo {
                override fun validate(json: String?): String {
                    normalizedReceived = json
                    return """{"valid":true,"errors":[]}"""
                }
                override fun write(json: String?, path: String?) = ""
                override fun read(path: String?) = ""
            },
        )

        generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertNotNull(assistOutput, "assist phase output must be forwarded")
        val forwarded = Json.parseToJsonElement(assistOutput.second).jsonObject
        val meta = forwarded["_meta"]!!.jsonObject
        val forwardedActivities = meta["activities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(activities, forwardedActivities, "forwarded assist output must carry _meta.activities")
        // normalize/verify must receive the clean manifest, _meta only rides the event channel
        assertNotNull(normalizedReceived)
        assertNull(
            Json.parseToJsonElement(normalizedReceived!!).jsonObject["_meta"],
            "normalize/verify must receive the manifest without _meta",
        )
    }

    @Test
    fun `repair onPhaseOutput injects _meta activities into the forwarded manifest`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        // Refined manifest with a hardcoded autoupdate version placeholder issue -> verify fails, repair runs
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"autoupdate":{"url":"https://example.com/1.0.0/app.zip"}}"""
        val fixedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val activities = listOf("Removed the hardcoded version from the autoupdate url")

        var repairOutput: Pair<String, String>? = null
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "manifest assistant"
            mockLLMToolCall(lenientFinishTool, FinalizePayload(fixedManifest, activities = activities)) onRequestContains "manifest repairer"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            phaseOutputListener = { p, out -> if (p == "repair") repairOutput = p to out },
        )

        generator.assist(
            manifestJson = initialManifest,
            instruction = "Add autoupdate",
            suggestedAppName = "initial-app",
        )

        assertNotNull(repairOutput, "repair phase output must be forwarded when verify fails")
        val forwarded = Json.parseToJsonElement(repairOutput.second).jsonObject
        val meta = forwarded["_meta"]!!.jsonObject
        val forwardedActivities = meta["activities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(activities, forwardedActivities, "forwarded repair output must carry _meta.activities")
    }

    @Test
    fun `assist returns issues and exhausted true when refined manifest contains validation errors`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        // Refined manifest with hardcoded autoupdate version placeholder issue
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"autoupdate":{"url":"https://example.com/1.0.0/app.zip"}}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "manifest assistant"
            // After verify fails, internal repair rounds (explanatory=false) run up to maxRetries=5 times.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "manifest repairer"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 200,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add autoupdate",
            suggestedAppName = "initial-app",
        )

        assertTrue(result.exhausted, "Should flag exhausted when issues exist")
        assertTrue(result.issues.isNotEmpty(), "Should return issues list")
        assertTrue(result.issues.any { it.contains("autoupdate") }, "Issues should describe the autoupdate placeholder error")
    }

    @Test
    fun `assist allows removing bin field without autoFillBin adding it back`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        // User requested removing bin; refined manifest has only shortcuts and no bin
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","shortcuts":[["app.exe","Initial App"]]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Remove bin attribute, keep only shortcuts",
            suggestedAppName = "initial-app",
        )

        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(result.manifest) as kotlinx.serialization.json.JsonObject
        assertNull(parsed["bin"], "bin field should remain absent when user removes it")
        assertNotNull(parsed["shortcuts"], "shortcuts field should remain present")
    }

    @Test
    fun `assist passes evidence to assist subgraph and receives updated manifest`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","App Launcher"]]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(refinedManifest)) onRequestContains "Detected Package & Extraction Facts"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = model,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add shortcut for main executable",
            evidence = "Archive contains: app.exe, config.ini",
            suggestedAppName = "app",
        )

        val expected = formatManifestJson(normalizeManifest(refinedManifest))
        assertEquals(expected, result.manifest)
    }

    // =========================================================================
    // Finalize two-parameter protocol: explanation end-to-end flow (1.1 + 1.2)
    // =========================================================================

    /** Standard research/analyze/generate fixtures for the explanation tests. */
    private fun explanationTestFixtures(): Triple<ResearchOutput, AnalyzeOutput, String> {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123",
                    extract_dir = "fd-v10.2.0-x86_64-pc-windows-msvc"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"]}"""
        return Triple(researchResult, analyzeResult, manifestJson)
    }

    @Test
    fun `ManifestResult explanation flows end-to-end from finalize explanation parameter`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val explanationText = "Generated a portable zip manifest and kept fd.exe on PATH."

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = explanationText)
            ) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertEquals(explanationText, result.explanation, "explanation must flow from finalize_task_result to ManifestResult")
        assertTrue(result.manifest.contains("10.2.0"), "manifest should still be produced normally")
    }

    @Test
    fun `explanation is null when finalize omits the explanation parameter`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = manifestJson)) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertNull(result.explanation, "old-format finalize without explanation must yield explanation=null")
    }

    @Test
    fun `internal repair round with null explanation does not erase the generate round explanation`() = runBlocking {
        // The generate round finalizes with an explanation, verify keeps failing
        // (failing manifestIo) so internal repair rounds (explanatory=false) run,
        // and those rounds finalize WITHOUT an explanation. The non-null-only
        // storage write must keep the generate-round explanation on the exhausted result.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val explanationText = "Portable zip with 64bit block."

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = explanationText)
            ) onRequestContains "GENERATE phase"
            // Internal repair rounds: no explanation parameter.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = manifestJson)) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            manifestIo = mockManifestIo,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.exhausted, "verify keeps failing, so the run must exhaust via the repair loop")
        assertEquals(
            explanationText,
            result.explanation,
            "repair rounds without explanation must not erase the generate-round explanation",
        )
    }

    @Test
    fun `repair round with empty-string explanation does not erase the generate round explanation`() = runBlocking {
        // The generate round finalizes with an explanation, verify keeps failing
        // (failing manifestIo) so internal repair rounds run, and one repair round
        // finalizes with an EMPTY STRING explanation. An empty string is not a valid
        // explanation: writing it to storage would erase the generate-round text.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val explanationText = "Portable zip with 64bit block."

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = explanationText)
            ) onRequestContains "GENERATE phase"
            // Repair rounds: empty-string explanation must not overwrite.
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = "")
            ) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            manifestIo = mockManifestIo,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.exhausted, "verify keeps failing, so the run must exhaust via the repair loop")
        assertEquals(
            explanationText,
            result.explanation,
            "empty-string repair explanation must not erase the generate-round explanation",
        )
    }

    @Test
    fun `repair round with whitespace-only explanation does not erase the generate round explanation`() = runBlocking {
        // Same protection for a whitespace-only explanation: blank text is not a
        // valid explanation and must not overwrite the earlier valid one.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val explanationText = "Portable zip with 64bit block."

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = explanationText)
            ) onRequestContains "GENERATE phase"
            // Repair rounds: whitespace-only explanation must not overwrite.
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = "   ")
            ) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            manifestIo = mockManifestIo,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.exhausted, "verify keeps failing, so the run must exhaust via the repair loop")
        assertEquals(
            explanationText,
            result.explanation,
            "whitespace-only repair explanation must not erase the generate-round explanation",
        )
    }

    @Test
    fun `repair round explanation is combined under the generate summary instead of overwriting it`() = runBlocking {
        // Regression: a fresh generate whose verify keeps failing drives internal repair
        // rounds that finalize with a repair explanation. That repair text used to
        // overwrite the generate round's manifest summary in ManifestResult.explanation.
        // It must now be appended under the generate summary.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val generateExplanation = "Generated a portable zip manifest keeping fd.exe on PATH."
        val repairExplanation = "Fixed the hardcoded autoupdate URL and rebalanced the 64bit block."

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = generateExplanation)
            ) onRequestContains "GENERATE phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = repairExplanation)
            ) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            manifestIo = mockManifestIo,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(result.exhausted, "verify keeps failing so the run must exhaust via the repair loop")
        assertTrue(
            result.explanation != null && result.explanation!!.startsWith(generateExplanation),
            "explanation must begin with the generate manifest summary, got: ${result.explanation}",
        )
        assertTrue(
            result.explanation!!.contains("Fix applied: $repairExplanation"),
            "explanation must carry the repair fix note, got: ${result.explanation}",
        )
    }

    @Test
    fun `no-repair generate returns the generate explanation uncombined`() = runBlocking {
        // The generate phase finalizes with an explanation and verify passes first try:
        // the explanation must be returned as-is, with no "Fix applied" repair suffix.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val explanationText = "Generated a portable zip manifest keeping fd.exe on PATH."

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson, explanation = explanationText)
            ) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertEquals(explanationText, result.explanation)
        assertTrue(!result.exhausted, "verify passes first try, so the run must not exhaust")
        assertTrue(
            result.explanation?.contains("Fix applied:") == false,
            "no-repair run must not append a fix note, got: ${result.explanation}",
        )
    }

    @Test
    fun `assist explanation stays the user-facing reply without a generate prefix`() = runBlocking {
        // Assist sessions never run a generate subgraph, so no generate summary is
        // recorded and the final explanation must remain exactly the assist reply.
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val explanationText = "Added the requested start menu shortcut."

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = refinedManifest, explanation = explanationText)
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertEquals(explanationText, result.explanation)
        assertTrue(
            result.explanation?.contains("Fix applied:") == false,
            "assist reply must not be rewritten with a fix note, got: ${result.explanation}",
        )
    }

    @Test
    fun `assist flows the finalize explanation into ManifestResult explanation`() = runBlocking {
        // User-driven assist (generator.assist, explanatory=true): the finalize
        // explanation must flow end-to-end into ManifestResult.explanation.
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val explanationText = "Added the requested start menu shortcut."

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = refinedManifest, explanation = explanationText)
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertEquals(
            explanationText,
            result.explanation,
            "assist finalize explanation must flow into ManifestResult.explanation",
        )
        assertTrue(result.manifest.contains("shortcuts"), "refined manifest should still be produced")
    }

    // =========================================================================
    // Question escape hatch (answer): end-to-end flow (part 2)
    // =========================================================================

    @Test
    fun `pure question assist returns answered result with unchanged manifest and no verify`() = runBlocking {
        // A user follow-up that is only a question (no change request): the model
        // finalizes with answered=true and returns the input manifest verbatim.
        val inputManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val explanationText = "The manifest already contains the shortcuts you asked about."

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = inputManifest, explanation = explanationText, answered = true)
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            onPhase = { phases.add(it) },
        )

        val result = generator.assist(
            manifestJson = inputManifest,
            instruction = "Does this manifest include a start menu shortcut?",
            suggestedAppName = "initial-app",
        )

        assertTrue(result.answered, "pure question must produce answered=true")
        assertEquals(explanationText, result.explanation)
        // manifest is the input echoed back verbatim (formatManifestJson handled)
        assertEquals(formatManifestJson(inputManifest), result.manifest)
        assertTrue(result.issues.isEmpty())
        // phases: only assist, no verify (escape bypasses normalize/verify)
        assertEquals(listOf("assist"), phases)
    }

    @Test
    fun `text-only answer without finalize is recovered with the assistant text as explanation`() = runBlocking {
        // Regression for the "Sorry, I could not produce an answer." bug: the model
        // replies with a plain text answer instead of calling finalize_task_result.
        // The text-only escape inside the assist subgraph must surface that text as
        // the explanation with the input manifest unchanged.
        val inputManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val answerText = "This app is built with Rust and uses the winsfs library."

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMAnswer(answerText) onRequestContains "manifest assistant"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            onPhase = { phases.add(it) },
        )

        val result = generator.assist(
            manifestJson = inputManifest,
            instruction = "What tech stack is this app built with?",
            suggestedAppName = "initial-app",
        )

        assertTrue(result.answered, "text-only answer must be recovered as an answered result")
        assertEquals(answerText, result.explanation, "the assistant text must become the explanation")
        assertEquals(formatManifestJson(inputManifest), result.manifest)
        assertEquals(listOf("assist"), phases)
    }

    @Test
    fun `text-only response during internal repair round is still a failure`() = runBlocking {
        // Guard: the text-only escape must stay disabled for the internal repair loop
        // (explanatory=false). Verify fails (stub ManifestIo), so the generate session
        // enters the repair loop; the repair round answers with plain text instead of
        // finalizing. The escape must not fire, so the run fails instead of returning
        // an answered result.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson)
            ) onRequestContains "GENERATE phase"
            mockLLMAnswer("Sure, let me check the manifest.") onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            manifestIo = mockManifestIo,
        )

        val error = runCatching {
            generator.generate("https://github.com/sharkdp/fd")
        }.exceptionOrNull()

        assertNotNull(error, "a text-only repair round must fail, not produce an answered result")
    }

    @Test
    fun `answered true but modified manifest is not treated as a pure answer`() = runBlocking {
        // Guard: the model sets answered=true but DID modify the manifest. The
        // checkAnswered node compares the finalize manifest against the input and
        // must route into normalize/verify (answered=false), not the escape.
        val inputManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val modifiedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = modifiedManifest, answered = true)
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            onPhase = { phases.add(it) },
        )

        val result = generator.assist(
            manifestJson = inputManifest,
            instruction = "Add a start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.answered, "modified manifest must NOT be treated as a pure answer")
        assertEquals(listOf("assist", "verify"), phases)
        assertTrue(result.manifest.contains("shortcuts"), "modified manifest must be preserved through normalize/verify")
    }

    @Test
    fun `assist without answered follows the normal modify behavior`() = runBlocking {
        // Regression: a user change request that omits `answered` (null) must behave
        // exactly like the old refine flow: assist -> normalize -> verify.
        val inputManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = refinedManifest)
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry.EMPTY,
            maxIterations = 50,
            onPhase = { phases.add(it) },
        )

        val result = generator.assist(
            manifestJson = inputManifest,
            instruction = "Add a start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.answered, "change request without answered must not be answered")
        assertEquals(listOf("assist", "verify"), phases)
        assertEquals(formatManifestJson(normalizeManifest(refinedManifest)), result.manifest)
    }

    @Test
    fun `internal repair loop emits repair phase and does not trigger the answer escape`() = runBlocking {
        // A generate session whose verify keeps failing drives the internal repair
        // loop (explanatory=false): onPhase must emit "repair", and a finalize with
        // answered=true but a fixed manifest must NOT be treated as a pure answer.
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val repairedManifest = """{"version":"10.2.0","description":"Fast find","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123","extract_dir":"fd-v10.2.0-x86_64-pc-windows-msvc"}},"bin":["fd.exe"],"shortcuts":[["fd.exe","fd"]]}"""

        val mockManifestIo = object : ManifestIo {
            override fun validate(json: String?) = """{"valid":false,"errors":["test validation error"]}"""
            override fun write(json: String?, path: String?) = ""
            override fun read(path: String?) = ""
        }

        val phases = mutableListOf<String>()
        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = manifestJson)
            ) onRequestContains "GENERATE phase"
            // Internal repair rounds finalize with answered=true but a DIFFERENT manifest:
            // the repair loop is never a pure-answer escape.
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = repairedManifest, answered = true)
            ) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            onPhase = { phases.add(it) },
            manifestIo = mockManifestIo,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue("repair" in phases, "internal repair loop must emit the repair phase, phases=$phases")
        assertTrue(!result.answered, "repair loop must not set answered")
        assertTrue(result.exhausted, "verify keeps failing so the run must exhaust")
    }

    // =========================================================================
    // verify_install: review agent install-test tool (agentic, fake verifier)
    // =========================================================================

    /** Deterministic in-memory ScoopVerifier capturing every verifyInstall call. */
    private class FakeScoopVerifier : com.scoopai.core.tools.api.ScoopVerifier {
        var calls: Int = 0
        var lastManifest: String? = null
        var lastAppName: String? = null
        var response: String =
            """{"success":true,"app_name":"scoop-ai-verify","exit_code":0,"output":"install ok"}"""

        override suspend fun verifyInstall(manifestJson: String, appName: String): String {
            calls++
            lastManifest = manifestJson
            lastAppName = appName
            return response
        }
    }

    private val installFailureVerifierResponse =
        """{"success":false,"app_name":"scoop-ai-verify","exit_code":1,"output":"verify-stub-install-failed: checksum mismatch"}"""

    private val reviewErrorJson =
        """{"approved":false,"issues":[{"severity":"error","field":"install","message":"Install test failed: the manifest did not install successfully"}],"summary":"Install test failed"}"""

    private val reviewApprovedJson =
        """{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}"""

    @Test
    fun `install test failure surfaces as error issue and drives the repair loop to exhaustion`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val fakeVerifier = FakeScoopVerifier().apply { response = installFailureVerifierResponse }
        val phases = mutableListOf<String>()

        // Tool instance used ONLY for mock LLM response registration; the review
        // agent executes its own instance from its injected registry.
        val mockToolRef = com.scoopai.core.agent.VerifyInstallTool(fakeVerifier) { "" }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // Review round 2 (last message = fake verifier output): always report the failure.
            mockLLMAnswer(reviewErrorJson) onCondition { it.contains("verify-stub-install-failed") }
            // Review round 1 (last message = bare manifest): model calls verify_install.
            // The NOTE-prefixed retest rounds are matched separately below.
            mockLLMToolCall(mockToolRef, com.scoopai.core.agent.VerifyInstallArgs("checking installability")) onCondition { it.contains("\"bin\"") && !it.contains("[[NOTE]]") }
            // Retest rounds after a failed install: the user message carries the NOTE.
            mockLLMToolCall(mockToolRef, com.scoopai.core.agent.VerifyInstallArgs("retesting after repair")) onRequestContains "[[NOTE]]"
            // Repair loop finalizes with the same manifest; review keeps failing.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = manifestJson)) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            onPhase = { phases.add(it) },
            scoopVerifier = fakeVerifier,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue(fakeVerifier.calls >= 1, "review agent must have invoked the verify_install tool, calls=${fakeVerifier.calls}")
        assertEquals("scoop-ai-verify", fakeVerifier.lastAppName, "appName must be the fixed whitelist-safe test name")
        assertTrue("repair" in phases, "install failure must trigger the repair loop, phases=$phases")
        assertTrue(result.exhausted, "persistent install failure must exhaust retries")
        assertTrue(
            result.issues.any { it.contains("Install test failed") },
            "the install failure must surface as an issue, got: ${result.issues}",
        )
    }

    @Test
    fun `install test failure recovered by repair produces a passing result`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val fakeVerifier = FakeScoopVerifier().apply { response = installFailureVerifierResponse }
        val phases = mutableListOf<String>()
        var reviewRounds = 0

        val mockToolRef = com.scoopai.core.agent.VerifyInstallTool(fakeVerifier) { "" }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // Review round 2: first run reports the failure, later runs approve.
            mockLLMAnswer(reviewErrorJson) onCondition {
                it.contains("verify-stub-install-failed") && reviewRounds++ == 0
            }
            mockLLMAnswer(reviewApprovedJson) onCondition { it.contains("verify-stub-install-failed") }
            // Review round 1 (last message = bare manifest): model calls verify_install.
            // The NOTE-prefixed retest round is matched separately below.
            mockLLMToolCall(mockToolRef, com.scoopai.core.agent.VerifyInstallArgs("checking installability")) onCondition { it.contains("\"bin\"") && !it.contains("[[NOTE]]") }
            // Retest round after a failed install: the user message carries the NOTE.
            mockLLMToolCall(mockToolRef, com.scoopai.core.agent.VerifyInstallArgs("retesting after repair")) onRequestContains "[[NOTE]]"
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = manifestJson)) onRequestContains "manifest repairer"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 200,
            onPhase = { phases.add(it) },
            scoopVerifier = fakeVerifier,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertTrue("repair" in phases, "first failing review must trigger repair, phases=$phases")
        assertTrue(!result.exhausted, "recovered review must pass without exhausting")
        assertTrue(result.manifest.contains("10.2.0"), "passing result must carry the manifest")
        assertTrue(fakeVerifier.calls >= 2, "each verify round must re-run the install test, calls=${fakeVerifier.calls}")
    }

    @Test
    fun `install test tool success and approved review pass with answered false`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val fakeVerifier = FakeScoopVerifier()
        val phases = mutableListOf<String>()

        val mockToolRef = com.scoopai.core.agent.VerifyInstallTool(fakeVerifier) { "" }

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // Review round 2 (tool result present): approve.
            mockLLMAnswer(reviewApprovedJson) onCondition { it.contains("install ok") }
            // Review round 1 (bare manifest): call verify_install.
            mockLLMToolCall(mockToolRef, com.scoopai.core.agent.VerifyInstallArgs("checking installability")) onCondition { it.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            onPhase = { phases.add(it) },
            scoopVerifier = fakeVerifier,
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertEquals(listOf("research", "analyze", "generate", "verify"), phases, "must pass without a repair phase")
        assertTrue(!result.exhausted, "approved review must not exhaust")
        assertTrue(!result.answered, "generate flow must never set answered")
        assertTrue(result.issues.isEmpty(), "no issues expected, got: ${result.issues}")
        assertEquals(1, fakeVerifier.calls, "review agent should call verify_install exactly once")
        assertEquals("scoop-ai-verify", fakeVerifier.lastAppName)
        assertTrue(
            fakeVerifier.lastManifest?.contains("10.2.0") == true,
            "verifier must receive the manifest under review, got: ${fakeVerifier.lastManifest}",
        )
    }

    @Test
    fun `without scoopVerifier the review runs tool-free and still passes`() = runBlocking {
        val (researchResult, analyzeResult, manifestJson) = explanationTestFixtures()
        val phases = mutableListOf<String>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            // No verify tool registered: review must answer with JSON on first call.
            mockLLMAnswer(reviewApprovedJson) onCondition { it.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            onPhase = { phases.add(it) },
            // scoopVerifier defaults to null: the no-tool path must stay intact.
        )

        val result = generator.generate("https://github.com/sharkdp/fd")

        assertEquals(listOf("research", "analyze", "generate", "verify"), phases)
        assertTrue(!result.exhausted)
        assertTrue(result.manifest.contains("10.2.0"))
    }

    // =========================================================================
    // helpers
    // =========================================================================

    @Test
    fun `runSession delegates to generate and assist correctly`() = runBlocking {
        val researchResult = ResearchOutput(
            status = ResearchStatus.OK,
            project = "sharkdp/fd",
            version = "10.2.0",
            suggested_app_name = "fd",
            windows_assets = listOf(
                WindowsAsset(
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    architecture = "64bit",
                    asset_type = "zip",
                    source = "release_api"
                )
            )
        )
        val analyzeResult = AnalyzeOutput(
            status = AnalyzeStatus.OK,
            strategy = "portable_zip",
            entries = listOf(
                AssetEntry(
                    architecture = "64bit",
                    url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                    hash = "abc123"
                )
            ),
            bin = emptyList()
        )
        val manifestJson = """{"version":"10.2.0","description":"Fast find","architecture":{"64bit":{"url":"https://example.com/fd.zip","hash":"abc123"}},"bin":["fd.exe"]}"""

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, researchResult) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, analyzeResult) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"Looks good."}""") onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val request = SessionRequest.Generate("https://github.com/sharkdp/fd")
        val result = generator.runSession(request)

        assertEquals("fd", result.suggestedAppName)
        assertTrue(result.manifest.contains("10.2.0"))
    }

    // =========================================================================
    // assistVerifier (B1): the assist/repair subgraph gets a verify_install tool
    // and the outer agent registry is extended so the schema resolves at runtime.
    // =========================================================================

    @Test
    fun `assist session with assistVerifier can call verify_install and still finalize`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val assistVerifier = FakeScoopVerifier()
        val phases = mutableListOf<String>()

        // The assist subgraph schema exposes verify_install; the mock drives the
        // model through a verify_install call then a finalize call, proving B1
        // (the outer registry resolves the tool by name at execution time).
        val mockAssistToolRef = com.scoopai.core.agent.VerifyInstallTool(assistVerifier) { "" }

        val promptExecutor = getMockExecutor {
            // Assist subgraph turn 1: model calls verify_install (prompt says "manifest assistant").
            mockLLMToolCall(mockAssistToolRef, com.scoopai.core.agent.VerifyInstallArgs("user asked to install-test")) onCondition { it.contains("manifest assistant") }
            // Assist subgraph turn 2: tool result ("install ok") is the last message; model finalizes.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest, explanation = "Added a Start Menu shortcut.")) onCondition { it.contains("install ok") }
            // Review agent approves the refined manifest (last message = manifest JSON).
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") && !text.contains("install ok") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            onPhase = { phases.add(it) },
            assistVerifier = assistVerifier,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(assistVerifier.calls >= 1, "assist subgraph must have invoked verify_install, calls=${assistVerifier.calls}")
        assertEquals(initialManifest, assistVerifier.lastManifest, "assist verifier must receive the ctx.manifest (currentManifest)")
        assertEquals(com.scoopai.core.agent.VerifyInstallTool.VERIFY_APP_NAME, assistVerifier.lastAppName)
        assertTrue(!result.exhausted, "assist must pass after the install-test round")
        assertEquals(listOf("assist", "verify"), phases, "must run assist then verify, phases=$phases")
    }

    @Test
    fun `assist session without assistVerifier stays tool-free and still passes`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""

        val promptExecutor = getMockExecutor {
            // No verify_install tool: the assist LLM finalizes directly.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest)) onRequestContains "manifest assistant"
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            // assistVerifier defaults to null: tool-free assist path must stay intact.
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.exhausted, "tool-free assist must pass")
        assertTrue(result.manifest.contains("shortcuts"), "assist must still apply the change")
    }

    // =========================================================================
    // saveHandler (P2): the assist subgraph gets a save_to_bucket tool backed by
    // the host callback, and prompts only mention it when the handler exists.
    // =========================================================================

    @Test
    fun `assist session with saveHandler can call save_to_bucket and still finalize`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        var saveCalls = 0
        var lastArgs: com.scoopai.core.agent.SaveToBucketArgs? = null
        val saveJson = """{"success":true,"path":"C:/scoop/buckets/main/initial-app.json","bucket":"main","name":"initial-app"}"""

        // The handler is the host implementation; the engine must not add save logic.
        val saveHandler: suspend (com.scoopai.core.agent.SaveToBucketArgs) -> String = { args ->
            saveCalls++
            lastArgs = args
            saveJson
        }
        val mockSaveToolRef = com.scoopai.core.agent.SaveToBucketTool(saveHandler)

        val promptExecutor = getMockExecutor {
            // Assist subgraph turn 1: model calls save_to_bucket (prompt advertises it).
            mockLLMToolCall(
                mockSaveToolRef,
                com.scoopai.core.agent.SaveToBucketArgs(bucket = "main", name = "initial-app"),
            ) onCondition { it.contains("manifest assistant") }
            // Assist subgraph turn 2: the save result is the last message; model finalizes.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest, explanation = "Saved to main.")) onCondition { it.contains("initial-app.json") }
            // Review agent approves the refined manifest (last message = manifest JSON).
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") && !text.contains("initial-app.json") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            saveHandler = saveHandler,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Save this manifest to my main bucket as initial-app",
            suggestedAppName = "initial-app",
        )

        assertEquals(1, saveCalls, "assist subgraph must invoke save_to_bucket exactly once")
        assertEquals("main", lastArgs?.bucket, "model-provided bucket must reach the host handler")
        assertEquals("initial-app", lastArgs?.name, "model-provided name must reach the host handler")
        assertTrue(!result.exhausted, "assist must pass after the save round")
        assertTrue(result.manifest.contains("shortcuts"), "assist must still return the refined manifest")
    }

    @Test
    fun `assist session without saveHandler never mentions save_to_bucket in any prompt`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val prompts = mutableListOf<String>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest)) onCondition { text ->
                prompts.add(text)
                text.contains("manifest assistant")
            }
            mockLLMAnswer(reviewApprovedJson) onCondition { text ->
                prompts.add(text)
                text.trim().startsWith("{")
            }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            // saveHandler defaults to null: no host, no tool, no prompt section.
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.exhausted, "no-handler assist must pass")
        assertTrue(
            prompts.none { it.contains("save_to_bucket") },
            "without a host handler no prompt may mention save_to_bucket, got ${prompts.size} prompts",
        )
    }

    // =========================================================================
    // installHandler (P3): the assist subgraph gets an install_app tool backed by
    // the host callback, and prompts only mention it when the handler exists.
    // =========================================================================

    @Test
    fun `assist session with installHandler can call install_app and still finalize`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        var installCalls = 0
        var lastBucket: String? = null
        var lastName: String? = null
        val installJson = """{"success":true,"app":"initial-app","bucket":"main-bucket-x"}"""

        // The handler is the host implementation; the engine must not add install logic.
        val installHandler: suspend (bucket: String?, name: String) -> String = { bucket, name ->
            installCalls++
            lastBucket = bucket
            lastName = name
            installJson
        }
        val mockInstallToolRef = com.scoopai.core.agent.InstallAppTool(installHandler)

        val promptExecutor = getMockExecutor {
            // Assist subgraph turn 1: model calls install_app (prompt advertises it).
            mockLLMToolCall(
                mockInstallToolRef,
                com.scoopai.core.agent.InstallAppArgs(bucket = "main", name = "initial-app"),
            ) onCondition { it.contains("manifest assistant") }
            // Assist subgraph turn 2: the install result is the last message; model finalizes.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest, explanation = "Installed.")) onCondition { it.contains("main-bucket-x") }
            // Review agent approves the refined manifest (last message = manifest JSON).
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") && !text.contains("main-bucket-x") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            installHandler = installHandler,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Install this app from my main bucket as initial-app",
            suggestedAppName = "initial-app",
        )

        assertEquals(1, installCalls, "assist subgraph must invoke install_app exactly once")
        assertEquals("main", lastBucket, "model-provided bucket must reach the host handler")
        assertEquals("initial-app", lastName, "model-provided name must reach the host handler")
        assertTrue(!result.exhausted, "assist must pass after the install round")
        assertTrue(result.manifest.contains("shortcuts"), "assist must still return the refined manifest")
    }

    @Test
    fun `assist session without installHandler never mentions install_app in any prompt`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val prompts = mutableListOf<String>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest)) onCondition { text ->
                prompts.add(text)
                text.contains("manifest assistant")
            }
            mockLLMAnswer(reviewApprovedJson) onCondition { text ->
                prompts.add(text)
                text.trim().startsWith("{")
            }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            // installHandler defaults to null: no host, no tool, no prompt section.
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.exhausted, "no-handler assist must pass")
        assertTrue(
            prompts.none { it.contains("install_app") },
            "without a host handler no prompt may mention install_app, got ${prompts.size} prompts",
        )
    }

    // =========================================================================
    // readManifestRefHandler: the assist subgraph gets a read_manifest_reference
    // tool backed by the host callback, and prompts only mention it when the
    // handler exists.
    // =========================================================================

    @Test
    fun `assist session with readManifestRefHandler can call read_manifest_reference and still finalize`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        var readCalls = 0
        var lastBucket: String? = null
        var lastName: String? = null
        val readJson = """{"bucket":"main","name":"golang","path":"main/golang.json","content":"{\"bin\":[\"go.exe\"]}"}"""

        // The handler is the host implementation; the engine must not add lookup logic.
        val readHandler: suspend (bucket: String, name: String) -> String = { bucket, name ->
            readCalls++
            lastBucket = bucket
            lastName = name
            readJson
        }
        val mockReadToolRef = com.scoopai.core.agent.ReadManifestRefTool(readHandler)

        val promptExecutor = getMockExecutor {
            // Assist subgraph turn 1: model calls read_manifest_reference (prompt advertises it).
            mockLLMToolCall(
                mockReadToolRef,
                com.scoopai.core.agent.ReadManifestRefArgs(bucket = "main", name = "golang"),
            ) onCondition { it.contains("manifest assistant") }
            // Assist subgraph turn 2: the read result is the last message; model finalizes.
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest, explanation = "Done.")) onCondition { it.contains("main/golang.json") }
            // Review agent approves the refined manifest (last message = manifest JSON).
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") && !text.contains("main/golang.json") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            readManifestRefHandler = readHandler,
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Copy the bin layout from @main/golang into this manifest",
            suggestedAppName = "initial-app",
        )

        assertEquals(1, readCalls, "assist subgraph must invoke read_manifest_reference exactly once")
        assertEquals("main", lastBucket, "model-provided bucket must reach the host handler")
        assertEquals("golang", lastName, "model-provided name must reach the host handler")
        assertTrue(!result.exhausted, "assist must pass after the read round")
        assertTrue(result.manifest.contains("shortcuts"), "assist must still return the refined manifest")
    }

    @Test
    fun `assist session without readManifestRefHandler never mentions read_manifest_reference in any prompt`() = runBlocking {
        val initialManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"]}"""
        val refinedManifest = """{"version":"1.0.0","description":"Initial app","url":"https://example.com/app.zip","bin":["app.exe"],"shortcuts":[["app.exe","Initial App"]]}"""
        val prompts = mutableListOf<String>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(lenientFinishTool, FinalizePayload(manifest = refinedManifest)) onCondition { text ->
                prompts.add(text)
                text.contains("manifest assistant")
            }
            mockLLMAnswer(reviewApprovedJson) onCondition { text ->
                prompts.add(text)
                text.trim().startsWith("{")
            }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            // readManifestRefHandler defaults to null: no host, no tool, no prompt section.
        )

        val result = generator.assist(
            manifestJson = initialManifest,
            instruction = "Add start menu shortcut for app.exe",
            suggestedAppName = "initial-app",
        )

        assertTrue(!result.exhausted, "no-handler assist must pass")
        assertTrue(
            prompts.none { it.contains("read_manifest_reference") },
            "without a host handler no prompt may mention read_manifest_reference, got ${prompts.size} prompts",
        )
    }

    // =========================================================================
    // Empty-manifest assist (reference-first conversation): the host may start
    // an Assist session with currentManifest="" (e.g. the user opens with an
    // @bucket/app reference or pure chat). The engine must still:
    // - accept a model-produced manifest through normalize/verify (no prior
    //   research/analyze data, expectedHashes empty, name-conflict check runs),
    // - keep the answered/text-only escapes working against a blank baseline,
    // - never misroute a blank finalize into the answeredManifest shortcut.
    // =========================================================================

    @Test
    fun `assist with empty current manifest accepts a model produced manifest end to end`() = runBlocking {
        val newManifest = """{"version":"1.2.3","description":"Brand new app","url":"https://example.com/new.zip","bin":["new.exe"]}"""
        val phases = mutableListOf<String>()

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = newManifest, explanation = "Created the manifest."),
            ) onRequestContains "manifest assistant"
            mockLLMAnswer(reviewApprovedJson) onCondition { text -> text.trim().startsWith("{") }
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            onPhase = { phases.add(it) },
        )

        val result = generator.assist(
            manifestJson = "",
            instruction = "Based on @main/golang, write a manifest for my new app",
            suggestedAppName = "my-new-app",
        )

        assertTrue(!result.exhausted, "a clean verify pass must not exhaust, issues: ${result.issues}")
        assertTrue(!result.answered, "a produced manifest is a change result, not a pure answer")
        assertEquals(
            formatManifestJson(normalizeManifest(newManifest)),
            result.manifest,
            "the model-produced manifest must flow through normalize/verify into the result",
        )
        assertEquals("my-new-app", result.suggestedAppName)
        assertEquals("Created the manifest.", result.explanation)
        assertEquals(listOf("assist", "verify"), phases, "empty-manifest assist runs assist then verify")
    }

    @Test
    fun `assist with empty current manifest treats an answered blank finalize as a pure answer`() = runBlocking {
        // Guard for the answeredManifest branch: with finalManifestKey="",
        // normalizeIfValid("")="" on both sides, so the isNotEmpty guard must keep
        // the blank finalize out of the answeredManifest shortcut; the textOnly
        // escape (blank manifest + explanation) is what makes it a pure answer.
        val explanationText = "The @main/golang manifest uses a flat bin layout."

        val promptExecutor = getMockExecutor {
            mockLLMToolCall(
                lenientFinishTool,
                FinalizePayload(manifest = "", explanation = explanationText, answered = true),
            ) onRequestContains "manifest assistant"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = "",
            instruction = "What bin layout does @main/golang use?",
            suggestedAppName = "golang",
        )

        assertTrue(result.answered, "a blank finalize with an explanation must be a pure answer")
        assertEquals(explanationText, result.explanation)
        assertEquals("", result.manifest, "buildFinalResult must output the blank baseline verbatim")
        assertTrue(result.issues.isEmpty(), "a pure answer must not surface issues")
    }

    @Test
    fun `assist with empty current manifest recovers a text only answer`() = runBlocking {
        // The text-only answer escape must also work when the session started
        // with a blank manifest: the model replies in plain text (no finalize),
        // and the reply becomes the explanation with answered=true.
        val answerText = "@main/golang keeps bin as a plain string; I can do the same for your app."

        val promptExecutor = getMockExecutor {
            mockLLMAnswer(answerText) onRequestContains "manifest assistant"
            mockLLMAnswer("").asDefaultResponse
        }

        val generator = ScoopManifestGenerator(
            promptExecutor = promptExecutor,
            model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        )

        val result = generator.assist(
            manifestJson = "",
            instruction = "Should I use a string or a list for bin?",
            suggestedAppName = "my-new-app",
        )

        assertTrue(result.answered, "a text-only reply must be recovered as an answered result")
        assertEquals(answerText, result.explanation)
        assertEquals("", result.manifest)
    }

    // ---------------------------------------------------------------------
    // koogToolResultToString: tool event result conversion

    @Test
    fun `koogToolResultToString unwraps string literal to raw content`() = runBlocking {
        val el = JSONLiteral(content = """{"success":true,"version":"1.2.3"}""", isString = true)
        val out = koogToolResultToString(el)
        assertEquals("""{"success":true,"version":"1.2.3"}""", out)
        assertTrue(out.startsWith("{"), "must yield a JSON object, not an escaped literal")
    }

    @Test
    fun `koogToolResultToString keeps json object as legal json text`() = runBlocking {
        val el = JSONObject(mapOf("success" to JSONLiteral("true", isString = false)))
        val out = koogToolResultToString(el)
        assertEquals(el.toString(), out)
        assertTrue(out.contains("success"), "must be valid JSON rendering")
    }

    @Test
    fun `koogToolResultToString maps null to null string`() = runBlocking {
        assertEquals("null", koogToolResultToString(null))
    }

    // =========================================================================
    // H3: priorContext injection
    // =========================================================================

    /**
     * Records the complete message list of every LLM call, so tests can assert
     * what the model actually saw (the older RecordingExecutor keeps only the
     * last message text).
     */
    private class FullPromptRecordingExecutor(
        private val delegate: ai.koog.prompt.executor.model.PromptExecutor,
    ) : ai.koog.prompt.executor.model.PromptExecutor() {
        val recordedMessages = mutableListOf<List<ai.koog.prompt.message.Message>>()

        override suspend fun execute(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
            tools: List<ai.koog.agents.core.tools.ToolDescriptor>,
        ): ai.koog.prompt.message.Message.Assistant {
            recordedMessages += prompt.messages.toList()
            return delegate.execute(prompt, model, tools)
        }

        override fun executeStreaming(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
            tools: List<ai.koog.agents.core.tools.ToolDescriptor>,
        ) = delegate.executeStreaming(prompt, model, tools)

        override suspend fun moderate(
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
        ) = delegate.moderate(prompt, model)

        override fun close() {
            delegate.close()
        }
    }

    private fun fdResearchOutput() = ResearchOutput(
        status = ResearchStatus.OK,
        project = "sharkdp/fd",
        version = "10.2.0",
        windows_assets = listOf(
            WindowsAsset(
                url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                architecture = "64bit",
                asset_type = "zip",
                source = "release_api"
            )
        )
    )

    private fun fdAnalyzeOutput() = AnalyzeOutput(
        status = AnalyzeStatus.OK,
        strategy = "portable_zip",
        entries = listOf(
            AssetEntry(
                architecture = "64bit",
                url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                hash = "abc123",
            )
        ),
        bin = emptyList()
    )

    private val fdManifest =
        """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123"}},"bin":["fd.exe"]}"""

    private fun assistMockExecutor() = getMockExecutor {
        mockLLMToolCall(
            lenientFinishTool,
            FinalizePayload(manifest = fdManifest, explanation = "added a shortcut"),
        ) onRequestContains "Scoop manifest assistant"
        mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
            text.trim().startsWith("{")
        }
        mockLLMAnswer("").asDefaultResponse
    }

    @Test
    fun `priorContext from the previous run is injected into the follow-up assist`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val transcripts = mutableListOf<String>()

        // Run 1: a full generate, capturing its transcript.
        val generateExecutor = getMockExecutor {
            mockLLMToolCall(researchFinishTool, fdResearchOutput()) onRequestContains "RESEARCH phase"
            mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                text.trim().startsWith("{")
            }
            mockLLMAnswer("").asDefaultResponse
        }
        ScoopManifestGenerator(
            promptExecutor = generateExecutor,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            callbacks = SessionCallbacks(onTranscript = { transcripts.add(it) }),
        ).generate("https://github.com/sharkdp/fd")
        val transcript = transcripts.single()

        // Baseline: the same assist run without prior context.
        val baselineRecording = FullPromptRecordingExecutor(assistMockExecutor())
        ScoopManifestGenerator(
            promptExecutor = baselineRecording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).assist(fdManifest, "add a shortcut")

        // Run 2: assist with the captured transcript as prior context.
        val recording = FullPromptRecordingExecutor(assistMockExecutor())
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).assist(fdManifest, "add a shortcut", priorContext = transcript)

        val firstPrompt = recording.recordedMessages.first()
        val baselinePrompt = baselineRecording.recordedMessages.first()
        assertTrue(
            firstPrompt.size > baselinePrompt.size,
            "prior messages must be prepended (baseline=${baselinePrompt.size}, withPrior=${firstPrompt.size})",
        )
        val joined = firstPrompt.joinToString("\n") { it.textContent() }
        assertTrue(joined.contains("sharkdp/fd"), "the prior research tool result must reach the model")
        assertTrue(
            firstPrompt.any { it.textContent().contains("RESEARCH phase") && it.textContent().contains("truncated") },
            "the injected prior text must be trimmed",
        )
        val injectedCalls = firstPrompt.flatMap { it.parts.filterIsInstance<MessagePart.Tool.Call>() }
        val injectedCallText = firstPrompt.any { message ->
            message.parts.filterIsInstance<MessagePart.Text>().any { it.text.contains("tool_call_id") }
        }
        assertTrue(
            injectedCalls.isNotEmpty() || injectedCallText,
            "injected prior history must keep the tool call shape (native Call or tool_call_id text): $joined",
        )
    }

    @Test
    fun `oversized priorContext is dropped and the prompt matches a run without history`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val hugePrior = ai.koog.prompt.dsl.prompt("previous") {
            user("task " + "u".repeat(100))
            repeat(20) { assistant("A".repeat(2_500)) }
        }
        val priorContext = com.scoopai.core.transcript.RunTranscriptCodec.encode(
            hugePrior,
            ai.koog.serialization.kotlinx.KotlinxSerializer(),
        )
        assertNull(
            com.scoopai.core.transcript.TranscriptTrimmer.trim(hugePrior.messages),
            "the fixture must exceed the prior context guardrail",
        )

        val baselineRecording = FullPromptRecordingExecutor(assistMockExecutor())
        ScoopManifestGenerator(
            promptExecutor = baselineRecording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).assist(fdManifest, "add a shortcut")

        val recording = FullPromptRecordingExecutor(assistMockExecutor())
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).assist(fdManifest, "add a shortcut", priorContext = priorContext)

        val firstPrompt = recording.recordedMessages.first()
        assertEquals(
            baselineRecording.recordedMessages.first().size,
            firstPrompt.size,
            "an oversized prior context must fail open to the current no-history behaviour",
        )
        assertTrue(
            firstPrompt.none { it.textContent().contains("AAAA") },
            "no part of the dropped prior context may reach the model",
        )
    }

    @Test
    fun `analyze phase sees a research web fetch result capped below 400 chars`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val marker = "WEB_FETCH_START"
        val page = marker + "P".repeat(600)
        val fetchTool = object : ai.koog.agents.core.tools.SimpleTool<WebFetchArgs>(
            argsType = typeToken<WebFetchArgs>(),
            name = com.scoopai.core.agent.PhaseTools.FETCH_WEB_PAGE,
            description = "web fetch stub",
        ) {
            override suspend fun execute(args: WebFetchArgs): String = page
        }
        val mock = getMockExecutor {
            mockLLMToolCall(fetchTool, WebFetchArgs("https://example.com/page")) onRequestContains "RESEARCH phase"
            mockLLMToolCall(researchFinishTool, fdResearchOutput()) onRequestContains marker
            mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
            mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
            mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                text.trim().startsWith("{")
            }
            mockLLMAnswer("").asDefaultResponse
        }
        val recording = FullPromptRecordingExecutor(mock)
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry { tools(listOf(fetchTool)) },
            maxIterations = 50,
        ).generate("https://github.com/sharkdp/fd")

        val analyzePrompt = recording.recordedMessages.first { messages ->
            messages.any { it.textContent().contains("ANALYSIS phase") }
        }
        val markerTexts = analyzePrompt.flatMap { message ->
            message.parts.filterIsInstance<MessagePart.Text>().map { it.text }
        }.filter { it.contains(marker) }
        val markerResults = analyzePrompt.flatMap { message ->
            message.parts.filterIsInstance<MessagePart.Tool.Result>().map { it.output }
        }.filter { it.contains(marker) }
        assertTrue(
            markerTexts.isNotEmpty() || markerResults.isNotEmpty(),
            "the research web fetch result must reach the analyze phase prompt",
        )
        markerTexts.forEach { text ->
            val resultField = runCatching {
                Json.parseToJsonElement(text).jsonObject["tool_result"]?.jsonPrimitive?.content
            }.getOrNull() ?: text
            assertTrue(resultField.length <= 400, "wrapped analyze tool_result is too long: ${resultField.length}")
        }
        markerResults.forEach { output ->
            assertTrue(output.length <= 400, "analyze tool result is too long: ${output.length}")
        }
    }

    @Serializable
    private data class WebFetchArgs(val url: String)

    @Test
    fun `resume from ANALYZE keeps the system prompt in the first analyze call`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val recording = FullPromptRecordingExecutor(
            getMockExecutor {
                mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                    text.trim().startsWith("{")
                }
                mockLLMAnswer("").asDefaultResponse
            }
        )
        val resumeData = com.scoopai.core.artifacts.ResumeData(
            fromStage = com.scoopai.core.artifacts.CheckpointResume.ResumeStage.ANALYZE,
            runId = "resume-system-analyze",
            researchOutput = fdResearchOutput(),
        )
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).generate("https://github.com/sharkdp/fd", resumeData = resumeData)

        val firstPrompt = recording.recordedMessages.first()
        assertTrue(
            firstPrompt.first() is Message.System,
            "restored checkpoint must keep the generator system prompt first, got: ${firstPrompt.map { it::class.simpleName }}",
        )
        val systemText = firstPrompt.first().textContent()
        assertTrue(
            systemText.contains("MANDATORY reply language rules"),
            "generator system prompt was lost on resume: $systemText",
        )
        assertTrue(
            systemText.contains("ASK_USER QUESTIONS"),
            "system prompt ask_user rules were lost on resume: $systemText",
        )
        val urlMessage = firstPrompt[1]
        assertTrue(
            urlMessage is Message.User,
            "second message must be the user URL, got: $urlMessage",
        )
        assertEquals("https://github.com/sharkdp/fd", urlMessage.textContent())
        assertTrue(
            firstPrompt.none { it.textContent().contains("RESEARCH phase") },
            "resume from ANALYZE must not rerun research: ${firstPrompt.map { it.textContent() }}",
        )
    }

    @Test
    fun `resume honors replyLanguage in the restored system prompt`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        suspend fun resumeSystemText(language: String?): String {
            val recording = FullPromptRecordingExecutor(
                getMockExecutor {
                    mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                    mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                    mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                        text.trim().startsWith("{")
                    }
                    mockLLMAnswer("").asDefaultResponse
                }
            )
            val resumeData = com.scoopai.core.artifacts.ResumeData(
                fromStage = com.scoopai.core.artifacts.CheckpointResume.ResumeStage.ANALYZE,
                runId = "resume-language-analyze",
                researchOutput = fdResearchOutput(),
            )
            ScoopManifestGenerator(
                promptExecutor = recording,
                model = model,
                toolRegistry = ToolRegistry {},
                maxIterations = 50,
                replyLanguage = language,
            ).generate("https://github.com/sharkdp/fd", resumeData = resumeData)
            return recording.recordedMessages.first().first { it is Message.System }.textContent()
        }

        val localized = resumeSystemText("Simplified Chinese")
        assertTrue(
            localized.contains("Otherwise reply in Simplified Chinese."),
            "restored system prompt must honor replyLanguage, got: $localized",
        )
        val neutral = resumeSystemText(null)
        assertTrue(
            neutral.contains("Otherwise keep your default reply language."),
            "restored system prompt must keep the default language fallback, got: $neutral",
        )
    }

    @Test
    fun `resume from GENERATE keeps the system prompt in the generate call`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val recording = FullPromptRecordingExecutor(
            getMockExecutor {
                mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                    text.trim().startsWith("{")
                }
                mockLLMAnswer("").asDefaultResponse
            }
        )
        val resumeData = com.scoopai.core.artifacts.ResumeData(
            fromStage = com.scoopai.core.artifacts.CheckpointResume.ResumeStage.GENERATE,
            runId = "resume-system-generate",
            researchOutput = fdResearchOutput(),
            analyzeOutput = fdAnalyzeOutput(),
        )
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).generate("https://github.com/sharkdp/fd", resumeData = resumeData)

        // The review agent shares promptExecutor, so isolate the generate call by its phase prompt.
        val generateCalls = recording.recordedMessages.filter { call ->
            call.any { it.textContent().contains("GENERATE phase") }
        }
        assertTrue(generateCalls.isNotEmpty(), "mock must record the resumed generate call")
        assertTrue(
            generateCalls.all { call -> call.none { it.textContent().contains("Scoop manifest review specialist") } },
            "phase filter must exclude the review agent prompt",
        )
        val generateCall = generateCalls.first()
        assertTrue(
            generateCall.first() is Message.System,
            "restored GENERATE call must lead with the system prompt, got: ${generateCall.map { it::class.simpleName }}",
        )
        assertTrue(
            generateCall.first().textContent().contains("MANDATORY reply language rules"),
            "GENERATE system prompt was lost on resume: ${generateCall.first().textContent()}",
        )
    }

    @Test
    fun `resume system prompt matches the fresh run system prompt byte for byte`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val language = "Simplified Chinese"
        val freshRecording = FullPromptRecordingExecutor(
            getMockExecutor {
                mockLLMToolCall(researchFinishTool, fdResearchOutput()) onRequestContains "RESEARCH phase"
                mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                    text.trim().startsWith("{")
                }
                mockLLMAnswer("").asDefaultResponse
            }
        )
        ScoopManifestGenerator(
            promptExecutor = freshRecording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            replyLanguage = language,
        ).generate("https://github.com/sharkdp/fd")
        val freshSystem = freshRecording.recordedMessages.first().first { it is Message.System }.textContent()

        val resumeRecording = FullPromptRecordingExecutor(
            getMockExecutor {
                mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                    text.trim().startsWith("{")
                }
                mockLLMAnswer("").asDefaultResponse
            }
        )
        val resumeData = com.scoopai.core.artifacts.ResumeData(
            fromStage = com.scoopai.core.artifacts.CheckpointResume.ResumeStage.ANALYZE,
            runId = "resume-system-parity",
            researchOutput = fdResearchOutput(),
        )
        ScoopManifestGenerator(
            promptExecutor = resumeRecording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            replyLanguage = language,
        ).generate("https://github.com/sharkdp/fd", resumeData = resumeData)
        val resumeSystem = resumeRecording.recordedMessages.first().first { it is Message.System }.textContent()

        assertEquals(freshSystem, resumeSystem, "resumed system prompt must match the fresh-run system prompt byte for byte")
    }

    @Test
    fun `resume checkpoint wins over priorContext`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash
        val priorContext = com.scoopai.core.transcript.RunTranscriptCodec.encode(
            ai.koog.prompt.dsl.prompt("previous") {
                user("You are now in the RESEARCH phase. old task")
            },
            ai.koog.serialization.kotlinx.KotlinxSerializer(),
        )
        val resumeData = com.scoopai.core.artifacts.ResumeData(
            fromStage = com.scoopai.core.artifacts.CheckpointResume.ResumeStage.ANALYZE,
            runId = "prior-context-resume",
            researchOutput = fdResearchOutput(),
        )

        val recording = FullPromptRecordingExecutor(
            getMockExecutor {
                mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                    text.trim().startsWith("{")
                }
                mockLLMAnswer("").asDefaultResponse
            }
        )
        ScoopManifestGenerator(
            promptExecutor = recording,
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
        ).generate("https://github.com/sharkdp/fd", resumeData = resumeData, priorContext = priorContext)

        val firstPrompt = recording.recordedMessages.first()
        assertTrue(
            firstPrompt.none { it.textContent().contains("RESEARCH phase") },
            "a checkpoint resume must not pre-seed priorContext (restoreDefault replaces the history)",
        )
    }

    @Test
    fun `generate threads replyLanguage into the research and analyze prompts`() = runBlocking {
        val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

        suspend fun runGenerate(language: String?): FullPromptRecordingExecutor {
            val recording = FullPromptRecordingExecutor(
                getMockExecutor {
                    mockLLMToolCall(researchFinishTool, fdResearchOutput()) onRequestContains "RESEARCH phase"
                    mockLLMToolCall(analyzeFinishTool, fdAnalyzeOutput()) onRequestContains "ANALYSIS phase"
                    mockLLMToolCall(generateFinishTool, fdManifest) onRequestContains "GENERATE phase"
                    mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
                        text.trim().startsWith("{")
                    }
                    mockLLMAnswer("").asDefaultResponse
                }
            )
            ScoopManifestGenerator(
                promptExecutor = recording,
                model = model,
                toolRegistry = ToolRegistry {},
                maxIterations = 50,
                replyLanguage = language,
            ).generate("https://github.com/sharkdp/fd")
            return recording
        }

        fun phasePrompt(recording: FullPromptRecordingExecutor, marker: String): String =
            recording.recordedMessages
                .map { messages -> messages.joinToString("\n") { it.textContent() } }
                .first { it.contains(marker) }

        val language = "Simplified Chinese"
        val localized = runGenerate(language)
        val researchLocalized = phasePrompt(localized, "RESEARCH phase")
        val analyzeLocalized = phasePrompt(localized, "ANALYSIS phase")
        assertTrue(researchLocalized.contains("IMPORTANT LANGUAGE RULE"), "got:\n$researchLocalized")
        assertTrue(researchLocalized.contains("Reply in $language."), "got:\n$researchLocalized")
        assertTrue(analyzeLocalized.contains("IMPORTANT LANGUAGE RULE"), "got:\n$analyzeLocalized")
        assertTrue(analyzeLocalized.contains("Reply in $language."), "got:\n$analyzeLocalized")

        val neutral = runGenerate(null)
        val researchNeutral = phasePrompt(neutral, "RESEARCH phase")
        val analyzeNeutral = phasePrompt(neutral, "ANALYSIS phase")
        assertFalse(researchNeutral.contains("IMPORTANT LANGUAGE RULE"), "got:\n$researchNeutral")
        assertFalse(researchNeutral.contains("Reply in "), "got:\n$researchNeutral")
        assertFalse(analyzeNeutral.contains("IMPORTANT LANGUAGE RULE"), "got:\n$analyzeNeutral")
        assertFalse(analyzeNeutral.contains("Reply in "), "got:\n$analyzeNeutral")
    }

    private fun createTempDir(): java.io.File {
        val dir = java.io.File(
            System.getProperty("java.io.tmpdir"),
            "scoopai-mocktest-${System.nanoTime()}"
        )
        dir.mkdirs()
        return dir
    }
}
