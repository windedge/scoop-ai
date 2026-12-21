package com.scoopai.core.agent.prompt

import com.scoopai.core.AssistContext
import com.scoopai.core.agent.AnalyzeOutput
import com.scoopai.core.agent.AnalyzeStatus
import com.scoopai.core.agent.PrefetchResult
import com.scoopai.core.agent.ResearchOutput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The mandatory rules block in the shared system prompt is the language
 * contract; phase prompts keep the concrete fallback language anchor, and the
 * generate prompt additionally anchors its finalize examples to the reply
 * language so weak models do not mimic the English-only examples.
 */
class PromptLanguageTest {

    // ---------------------------------------------------------------
    // shared system prompt: golden wording and the nullable fallback
    // ---------------------------------------------------------------

    private val base =
        "You are a Scoop manifest generator. You generate and assist Scoop bucket manifests for Windows software. " +
            "Style: never use em dashes (" + EM_DASH + ") or en dashes (" + EN_DASH + "). " +
            "Use commas, colons, parentheses or plain hyphens (-) instead."

    private val ruleOne =
        "1. If the instruction in THIS request is written in a natural language, reply in that language. " +
            "URLs, paths, manifest field names, code, @bucket/app references and quoted log text do not count. " +
            "When several natural languages are mixed, anchor on the sentences the user wrote themselves; " +
            "quoted or pasted passages do not decide."

    private val ruleThree =
        "3. The finalize explanation, the no_windows_assets user_explanation and activities parameters, " +
            "ask_user question text and your tool-call intent lines are user-visible PROSE and follow rules 1 " +
            "and 2 even though activities is a JSON string array. The following are ALWAYS English: manifest " +
            "field values (description, notes, ...), phase JSON data fields (notes, alternatives, " +
            "persist_targets, ...), and review issue strings."

    private fun expectedSystemPrompt(ruleTwo: String): String =
        "MANDATORY reply language rules (override defaults when conflicting). " +
            "They apply to the prose the user sees: the finalize explanation and activities parameters, " +
            "the one-line intent before each tool call, ask_user question text, and direct answers:\n" +
            ruleOne + "\n" + ruleTwo + "\n" + ruleThree + "\n\n" + base + "\n\n" + ASK_USER_PLAN_RULES

    @Test
    fun `null replyLanguage gets the rules block with a default-language fallback`() {
        assertEquals(
            expectedSystemPrompt("2. Otherwise keep your default reply language."),
            buildGeneratorSystemPrompt(),
        )
    }

    @Test
    fun `configured replyLanguage replaces only the fallback rule`() {
        assertEquals(
            expectedSystemPrompt("2. Otherwise reply in Simplified Chinese."),
            buildGeneratorSystemPrompt("Simplified Chinese"),
        )
    }

    @Test
    fun `user_explanation is user-visible prose not an always-English data field`() {
        val prompt = buildGeneratorSystemPrompt("Simplified Chinese")
        assertTrue(
            prompt.contains("no_windows_assets user_explanation"),
            "rule 3 must classify user_explanation as user-visible prose, got:\n$prompt",
        )
        val alwaysEnglish = prompt.substringAfter("The following are ALWAYS English:")
        assertFalse(
            alwaysEnglish.substringBefore("\n\n").contains("user_explanation"),
            "user_explanation must not stay in the always-English list, got:\n$prompt",
        )
    }

    @Test
    fun `rules block stays at the front of the system prompt`() {
        val prompt = buildGeneratorSystemPrompt("German")
        assertTrue(prompt.startsWith("MANDATORY reply language rules"), "got:\n$prompt")
        assertTrue(prompt.indexOf(base) > 0, "the legacy identity line must follow the rules block, got:\n$prompt")
    }

    // ---------------------------------------------------------------
    // user layer: concrete language name anchor, exactly once
    // ---------------------------------------------------------------

    private fun anchorFor(language: String) =
        "The explanation, the activities, the one-line intent before each tool call " +
            "and any direct answers MUST be written in $language."

    private fun tailAnchorFor(language: String) =
        "Write the finalize explanation, the activities and the one-line intent " +
            "before each tool call in $language."

    private fun countOccurrences(haystack: String, needle: String): Int =
        haystack.split(needle).size - 1

    @Test
    fun `assist prompt carries the unconditional user-layer anchor`() {
        val prompt = buildAssistPrompt(assistContext(), replyLanguage = "Simplified Chinese")
        val anchor = anchorFor("Simplified Chinese")
        assertTrue(prompt.contains(anchor), "got:\n$prompt")
        assertTrue(countOccurrences(prompt, anchor) >= 1)
        assertFalse(prompt.contains("when the user's instruction does not specify another natural language"))
    }

    @Test
    fun `repair prompt carries the unconditional user-layer anchor`() {
        val prompt = buildRepairPrompt(repairContext(), replyLanguage = "German")
        val anchor = anchorFor("German")
        assertTrue(prompt.contains(anchor), "got:\n$prompt")
        assertTrue(countOccurrences(prompt, anchor) >= 1)
        assertFalse(prompt.contains("when the user's instruction does not specify another natural language"))
    }

    @Test
    fun `assist and repair user-layer anchors name the tool-call intent`() {
        val language = "Simplified Chinese"
        val prompts = mapOf(
            "assist" to buildAssistPrompt(assistContext(), replyLanguage = language),
            "repair" to buildRepairPrompt(repairContext(), replyLanguage = language),
        )
        prompts.forEach { (name, prompt) ->
            val anchors = listOf(anchorFor(language), tailAnchorFor(language))
            anchors.forEach { anchor ->
                assertTrue(prompt.contains(anchor), "$name must contain the anchor: $anchor")
                assertTrue(anchor.contains("intent"), "$name anchor must name intent: $anchor")
            }
        }
    }

    @Test
    fun `assist and repair activity bullets label their English examples`() {
        val language = "Simplified Chinese"
        val latin = "Write every activity sentence in $language; the examples in this bullet are English only."
        val assist = buildAssistPrompt(assistContext(), replyLanguage = language)
        val repair = buildRepairPrompt(repairContext(), replyLanguage = language)
        assertTrue(assist.contains(latin), "got:\n$assist")
        assertTrue(repair.contains(latin), "got:\n$repair")
    }

    @Test
    fun `assist and repair prompts end with the reply-language tail anchor`() {
        val language = "German"
        val tail = tailAnchorFor(language)
        val prompts = mapOf(
            "assist" to buildAssistPrompt(assistContext(), replyLanguage = language),
            "repair" to buildRepairPrompt(repairContext(), replyLanguage = language),
        )
        prompts.forEach { (name, prompt) ->
            assertTrue(prompt.indexOf("## Attempt") < prompt.indexOf(tail), "$name: tail anchor must follow Attempt")
            assertTrue(prompt.trimEnd().endsWith(tail), "$name must end with the tail anchor, got:\n$prompt")
        }
    }

    @Test
    fun `assist and repair prompts without replyLanguage omit the anchor`() {
        val assist = buildAssistPrompt(assistContext())
        val repair = buildRepairPrompt(repairContext())
        assertFalse(assist.contains("MUST be written in"))
        assertFalse(repair.contains("MUST be written in"))
        assertFalse(assist.contains("Write every activity sentence in"))
        assertFalse(repair.contains("Write the finalize explanation"))
    }

    // ---------------------------------------------------------------
    // generate prompt: language anchor at the finalize instructions
    // ---------------------------------------------------------------

    @Test
    fun `generate prompt anchors explanation and activities to the reply language`() {
        val prompt = buildGeneratePrompt(
            skeleton = "{}",
            analyze = minimalAnalyze(),
            outputPath = null,
            replyLanguage = "Simplified Chinese",
        )
        assertTrue(
            prompt.contains(
                "The explanation and the activities MUST be written in Simplified Chinese; " +
                    "manifest field values stay in English."
            ),
            "got:\n$prompt",
        )
    }

    @Test
    fun `generate prompt notes the finalize examples are English only`() {
        val prompt = buildGeneratePrompt(
            skeleton = "{}",
            analyze = minimalAnalyze(),
            outputPath = null,
            replyLanguage = "German",
        )
        assertTrue(
            prompt.contains("The finalize examples above are in English only") &&
                prompt.contains("write the actual explanation and activities values in German"),
            "got:\n$prompt",
        )
    }

    @Test
    fun `generate prompt without replyLanguage omits the language anchor`() {
        val prompt = buildGeneratePrompt(skeleton = "{}", analyze = minimalAnalyze(), outputPath = null)
        assertFalse(prompt.contains("MUST be written in"))
    }

    // ---------------------------------------------------------------
    // phase prompts: no duplicate language clauses
    // ---------------------------------------------------------------

    @Test
    fun `phase prompts do not repeat the system-prompt language clause`() {
        val clause = "in the language defined by the Reply language rules in the system prompt"
        val prefetch = PrefetchResult(
            isGitHub = true,
            owner = "sharkdp",
            repo = "fd",
            originalUrl = "https://github.com/sharkdp/fd",
        )
        val prompts = mapOf(
            "research" to buildResearchPrompt(prefetch),
            "analyze" to buildAnalyzePrompt(ResearchOutput()),
            "generate" to buildGeneratePrompt(skeleton = "{}", analyze = minimalAnalyze(), outputPath = null),
            "assist" to buildAssistPrompt(assistContext()),
            "repair" to buildRepairPrompt(repairContext()),
        )
        prompts.forEach { (name, prompt) ->
            assertFalse(prompt.contains(clause), "$name must not repeat the rules clause")
        }
    }

    @Test
    fun `research and analyze prompts anchor tool-call intent to the reply language`() {
        val language = "Simplified Chinese"
        val tail =
            "The instructions above are written in English only. " +
                "The one-line intent before each tool call MUST be written in $language."
        val research = buildResearchPrompt(samplePrefetch(), replyLanguage = language)
        val analyze = buildAnalyzePrompt(ResearchOutput(), replyLanguage = language)
        mapOf("research" to research, "analyze" to analyze).forEach { (name, prompt) ->
            assertTrue(prompt.trimEnd().endsWith(tail), "$name must end with the tail anchor, got:\n$prompt")
            assertTrue(
                prompt.contains(
                    "write one short sentence in $language stating what you are about to fetch or inspect, and why.",
                ),
                "$name must request the intent in $language, got:\n$prompt",
            )
        }
    }

    @Test
    fun `research and analyze prompts open with the language rule and task reply line`() {
        val language = "Simplified Chinese"
        val declaration =
            "IMPORTANT LANGUAGE RULE: You must write all of your own prose " +
                "(including the one-line intent before each tool call) in $language. " +
                "Everything below is written in English as instructions/examples only and does not change this rule."
        val research = buildResearchPrompt(samplePrefetch(), replyLanguage = language)
        val analyze = buildAnalyzePrompt(ResearchOutput(), replyLanguage = language)
        mapOf("research" to research, "analyze" to analyze).forEach { (name, prompt) ->
            assertTrue(
                prompt.take(1200).contains(declaration),
                "$name must declare the language rule at the start, got:\n${prompt.take(1200)}",
            )
            assertTrue(
                prompt.contains("Reply in $language."),
                "$name must carry the task reply line, got:\n$prompt",
            )
        }
        assertTrue(
            research.contains("Research the project at: https://github.com/sharkdp/fd\nReply in $language."),
            "research task must request the reply language, got:\n$research",
        )
        assertTrue(
            analyze.contains("## Your Task\n\nReply in $language."),
            "analyze task must request the reply language, got:\n$analyze",
        )
    }

    @Test
    fun `research prompt writes user_explanation in the reply language`() {
        val language = "Simplified Chinese"
        val research = buildResearchPrompt(samplePrefetch(), replyLanguage = language)
        assertTrue(
            research.contains("write the `user_explanation` field in $language"),
            "research prompt must require user_explanation in $language, got:\n$research",
        )
        assertTrue(
            research.contains("written in the reply language"),
            "schema description must tell the model user_explanation follows the reply language, got:\n$research",
        )

        val noLanguage = buildResearchPrompt(samplePrefetch())
        assertFalse(
            noLanguage.contains("write the `user_explanation` field in"),
            "null replyLanguage must not add a language clause, got:\n$noLanguage",
        )
    }

    @Test
    fun `research and analyze prompts without replyLanguage keep the English instruction`() {
        val research = buildResearchPrompt(samplePrefetch())
        val analyze = buildAnalyzePrompt(ResearchOutput())
        listOf("research" to research, "analyze" to analyze).forEach { (name, prompt) ->
            assertFalse(prompt.contains("The instructions above are written in English only"), name)
            assertFalse(prompt.contains("MUST be written in"), name)
            assertFalse(prompt.contains("IMPORTANT LANGUAGE RULE"), name)
            assertFalse(prompt.contains("Reply in "), name)
            assertTrue(
                prompt.contains(
                    "Before each tool call, write one short sentence stating what you are about to fetch or inspect, and why.",
                ),
                "$name must keep the original English instruction, got:\n$prompt",
            )
        }
    }

    @Test
    fun `install test phrasing examples keep their user language wording`() {
        val prompt = buildAssistPrompt(assistContext(), installTestActive = true)
        assertTrue(prompt.contains("their equivalents in the user's language"), "got:\n$prompt")
    }

    // ---------------------------------------------------------------
    // review prompt: English issues, machine-consumed JSON
    // ---------------------------------------------------------------

    @Test
    fun `review prompt pins issue strings to English for machine consumers`() {
        val prompt = buildReviewSystemPrompt(hasInstallTest = true)
        assertTrue(prompt.contains("Return each issue string in English."), "got:\n$prompt")
        assertTrue(prompt.contains("Your output is machine-consumed JSON, not user-facing."), "got:\n$prompt")
    }

    @Test
    fun `research prompt without replyLanguage keeps the HEAD pre-collected no-call line`() {
        val research = buildResearchPrompt(samplePrefetch())
        val headLine = "Do NOT call: `fetchRepoInfo`, `fetchLatestRelease`, `parseGitHubUrl` " +
            EM_DASH + " data already collected."
        assertTrue(
            research.contains(headLine),
            "null replyLanguage must keep the original HEAD sentence verbatim, got:\n$research",
        )
    }

    // ---------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------

    private fun samplePrefetch() = PrefetchResult(
        isGitHub = true,
        owner = "sharkdp",
        repo = "fd",
        originalUrl = "https://github.com/sharkdp/fd",
    )

    private fun minimalAnalyze() = AnalyzeOutput(
        status = AnalyzeStatus.OK,
        strategy = "portable_zip",
        entries = emptyList(),
        bin = emptyList(),
    )

    private fun assistContext() = AssistContext(
        manifest = """{"version":"1.0.0"}""",
        feedback = "Remove bin, keep shortcuts",
        retryCount = 1,
        explanatory = true,
    )

    private fun repairContext() = AssistContext(
        manifest = """{"version":"1.0.0"}""",
        feedback = "fix bin",
        retryCount = 1,
        explanatory = false,
    )
}
