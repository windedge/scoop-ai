## Project Overview

Scoop manifest generator based on the Koog AI Agent. Three-phase agent (research / analyze / generate).

## Key Files

- `core/src/commonMain/kotlin/com/scoopai/core/agent/prompt/PhasePrompts.kt` - three-phase prompts
- `core/src/commonMain/kotlin/com/scoopai/core/agent/prompt/ReviewPrompts.kt` - review agent prompt
- `core/src/commonMain/kotlin/com/scoopai/core/agent/ReferenceManifests.kt` - reference manifests
- `core/src/commonMain/kotlin/com/scoopai/core/ScoopManifestGenerator.kt` - main three-phase agent flow
- `core/src/commonMain/kotlin/com/scoopai/core/agent/ScoopManifestStrategy.kt` - strategy graph (including configuration)
- `tools/src/jvmMain/kotlin/com/scoopai/tools/llm/LlmProviderFactory.kt` - DeepSeek openai-compatible workaround
- `tools/src/jvmMain/kotlin/com/scoopai/tools/http/ProxyConfig.kt` - scoop proxy grammar parser and `ProxyConfig` policy (System / Direct / Custom); `HttpClient.kt` (object `HttpClients`) is the single JDK HttpClient factory that applies it
- `tools/src/jvmMain/kotlin/com/scoopai/tools/manifest/FileManifestIo.kt` - manifest writing/validation
- `cli/src/main/kotlin/com/scoopai/cli/Main.kt` - CLI entry point

## Koog Workaround Ledger (consolidated in KoogCompat)

Runtime workarounds kept for Koog version defects are consolidated into a single seam in
`core/src/commonMain/kotlin/com/scoopai/core/llm/KoogCompat.kt`, with three entry points:
`decorateHttpClient` (HTTP interceptor chain assembly: stripToolChoice plus three response
rewrites, enabled when openaiCompatibleOnly=true), `decorateModel` (removes the ToolChoice
capability at runtime), and `finishTool` (internal LenientStringFinishTool). A fourth entry,
`koogRuntimeVersion`, detects the loaded Koog version for the transcript stamp, and the
transcript snapshot seam (`RunTranscript` reading `llm.readSession`, `Message`
serialization) is documented in the same KDoc because it has nothing to decorate. The
vendored sibling copy `AssistSubgraphWithImages.kt` stays in place in the agent package.
Trigger and retirement conditions for each entry are documented in its KDoc; check the KDoc
entry by entry when upgrading Koog, and do not duplicate the list in this file.

Two retired entries are kept for reference:

- **Done: fixDoubleEncoding removed with Koog 1.1.1.** This interceptor worked around the
  double encoding of tool call arguments / tool result content in Koog 1.0.0 (Koog #2096).
  Upstream fixed the root cause in 1.1.1, so `RequestInterceptors.fixDoubleEncoding` and its
  helpers `fixAssistantMessage` / `fixToolMessage` / `unwrapIfDoubleEncoded` were removed
  entirely, and `add(::fixDoubleEncoding)` was dropped from the `LlmProviderFactory`
  interceptor chain. Regression evidence:
  `tools/.../llm/ReasoningRetryStubGatewayTest` asserts that the real request body captured
  by the gateway no longer contains double-encoding markers;
  `core/.../llm/RequestInterceptorsTest` asserts that single-encoded request bodies pass
  through unchanged.

- **Done: DeepSeek special case in the openai-compatible capability layer removed.**
  Previously `LlmProviderFactory.openAICompatibleCapabilities(modelName)` injected
  `Thinking` and stripped `ToolChoice` for model names containing "deepseek",
  `defaultModel()` borrowed contextLength/maxOutputTokens from `DeepSeekV4Flash`, and
  `isDeepSeekModelName()` decided whether to enable downgradeToolChoice in the interceptor
  chain. Capabilities are now the standard set without `Thinking`
  (Temperature/ToolChoice/Schema.Basic/Standard/Tools/Completion/
  OpenAIEndpoint.Completions), `defaultModel()` uses the generic model name branch, and
  `isDeepSeekModelName()` and all DeepSeek-specific branches were removed (the deepseek
  provider's own `deepSeekCapabilities()` is unaffected). Reasoning retries are handled by
  `ScoopManifestGenerator.modelWithoutToolChoice` stripping ToolChoice at runtime,
  independent of capability declarations.

## Build Command

```bat
cd C:/Seafile/Works/kotlin/scoop-ai && cmd //c gradlew.bat :cli:shadowJar
```

Output: `cli/build/libs/cli-0.1.24-all.jar`

## Run Command Template

```bat
cd C:/Seafile/Works/kotlin/scoop-ai && cmd //c "set SCOOP_AI_PROVIDER=openai-compatible&& set SCOOP_AI_API_KEY=sk-xxxx&& set SCOOP_AI_BASE_URL=http://192.168.40.130:8317&& set SCOOP_AI_MODEL=opencode/deepseek-v4-flash&& java -jar cli/build/libs/cli-0.1.24-all.jar <GitHub URL>"
```

## Verification Flow (required after every change)

After a change, complete all three steps below; none may be skipped.

Use `scripts/test-report.py` to count tests instead of hand-written grep/python pipelines.

### 1. Generate a Package

Use the run command above to generate a manifest. Confirm that all three phases
(research / analyze / generate) succeed with no iteration-limit errors.

### 2. Installation Test

Copy the generated manifest under a test name before installing it, to avoid conflicting
with the installed package under the real name:

```bat
cd C:/Seafile/Works/kotlin/scoop-ai
mkdir -p .verify
cp bucket/<app>.json .verify/<app>-ai-test.json
scoop install C:\Seafile\Works\kotlin\scoop-ai\.verify\<app>-ai-test.json -s
```

After confirming a successful install, uninstall immediately to clean up:

```bat
scoop uninstall <app>-ai-test
```

### 3. Compare With the Official Manifest

Compare `bucket/<app>.json` with the official manifest in the local Scoop bucket field by field:

- Official main bucket path: `C:\Users\xujl\scoop\buckets\main\bucket\`
- Official extras bucket path: `C:\Users\xujl\scoop\buckets\extras\bucket\`

Focus on:
- whether `bin` contains helper executables that should not be there
- whether `license` is accurate (`-only` / `-or-later` suffixes, multiple licenses)
- whether `extract_dir` is correct
- whether `shortcuts` / `persist` / `pre_install` follow GUI package best practices
- whether `checkver` / `autoupdate` are reliable

## Tests

When writing or modifying tests (mock executor / HTTP stub / strategy graph tests / JSON
encoding tricks / serialization cases), follow the patterns in the existing test sources
(`RequestInterceptorsTest`, `ReasoningRetryStubGatewayTest`, `ScoopManifestGeneratorMockTest`).

## Reference Projects
- koog: C:\src\kotlin\koog

## Development Flow: TDD (Test-Driven Development)

All feature development must follow the TDD cycle: **red -> green -> refactor**.

### TDD Rules

1. **Write the test first**: any new feature or bug fix starts with a failing test (red)
2. **Minimal implementation**: write just enough code to pass the test (green), no over-design
3. **Refactor**: once the test passes, improve the structure and rerun the tests after each refactor
4. **Run tests at every step**: once after writing the test, once after the implementation, and once after refactoring

### Concrete Steps

```
1. Analyze the requirement -> split into small testable units
2. Write the test -> gradlew.bat :scoop-ai-core:cleanJvmTest :scoop-ai-core:jvmTest --rerun-tasks (expected to fail)
3. Write the implementation (just enough to pass the test)
4. gradlew.bat :scoop-ai-core:cleanJvmTest :scoop-ai-core:jvmTest --rerun-tasks (expected to pass)
5. Refactor if needed -> rerun the tests to confirm nothing broke
6. Commit only after everything passes
```

## Notes

- Do not commit to git automatically unless the user explicitly asks
- The remaining issues are at the agent strategy level, not the protocol level
- Packages verified successfully: ripgrep, fd, WinMerge, SumatraPDF, WezTerm, CopyQ
- **Write tests first when developing new features; let tests drive the implementation**
- Task descriptions reference code by symbol names (functions/classes/constants); line numbers are hints only and go stale
- Baseline test numbers are not authoritative; report the actual count and the list of failures
