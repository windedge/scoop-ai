# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.26] - Unreleased

### Added

- Follow-up runs start with the previous run's full context, so a cancelled run keeps its research history

### Fixed

- Resuming from a checkpoint keeps the generator rules, including the reply language
- Research and analyze progress notes follow the reply language
- The no-Windows-assets explanation follows the reply language, with a translated fallback

## [0.1.25] - 2026-12-10

### Added

- Proxy support for all engine HTTP and LLM calls, following Scoop proxy settings.
- Reply language setting for hosts, so replies follow the UI language while manifest data stays English.

### Fixed

- Tool registration no longer crashes on the JVM when a tool set declares a private inline helper.
- Reply language rules lead the system prompt and cover tool-call notes, so replies no longer fall back to English.
- Streaming and line responses share one timeout, so a stalled gateway cannot hang a run.
- Autoupdate hashes are used only when a checksum source exists; guessed URLs are validated.
- `ask_user` questions restate the plan, and option values and `persist` strings are handled reliably.

### Changed

- Maven coordinates moved to `io.github.windedge` and modules renamed to `scoop-ai-core` / `scoop-ai-tools` (breaking).
- Cache finalization reuses hard links, so repeat installs share downloads.
- MIT license added and CI runs on multiple platforms.

## [0.1.15] - 2026-10-23

### Added

- Single provider endpoint table, so every provider honors base URL overrides.

### Fixed

- Retry window shared by Anthropic and Ollama clients; assist saves keeping the referenced app's name no longer conflict.

## [0.1.14] - 2026-10-20

### Added

- Assist sessions expose read-only GitHub and web tools so chat answers cite sources.

### Fixed

- Wider HTTP retry window and connect timeouts, so an unreachable host cannot hang a run.

## [0.1.13] - 2026-10-06

### Changed

- Tool activity events carry the model's stated intent.
- The system prompt forbids em and en dashes in model output.

## [0.1.10] - 2026-09-24

### Added

- `read_manifest_reference` tool resolves `@bucket/app` references for assist sessions.

## [0.1.9] - 2026-09-21

### Added

- Hash auto-fix corrects invalid SHA-256 hashes without spending repair rounds; repair retries raised to 5.
- `install_app` accepts a missing bucket for direct installs.

### Fixed

- Text-only assist answers are shown as explanations instead of a failure.

## [0.1.8] - 2026-09-07

### Added

- `verify_install` tool runs install tests during review and assist flows with self-diagnosing failures.
- Host callback tools `install_app` and `save_to_bucket` for assist sessions.

### Changed

- Install verification is always on; `ScoopAiConfig.verify` and the CLI `--verify` flag are removed (breaking).

### Fixed

- Windows resolves scoop via `scoop.cmd`; tool events keep full results, the generate summary survives repair, and review retests after fixes.

## [0.1.7] - 2026-09-02

### Changed

- `refine` renamed to assist/repair (`SessionRequest.Assist`, `generator.assist()`) (breaking).

## [0.1.6] - 2026-09-01

### Added

- Real-time tool activity events and an AI explanation in the result, plus multi-round refine history.

### Changed

- Prompts prefer the GitHub About description and enforce Scoop description standards; HTTP retries use backoff with jitter; NSIS `#/dl.7z` extraction is understood.

## [0.1.5] - 2026-08-27

### Added

- Phase output listener and `ResumeData.fromPhaseOutputs` to build resume data from phase outputs.

## [0.1.4] - 2026-08-18

### Added

- `--from <analyze|generate>` checkpoint resume, plus CLI subcommands (`generate`, `doctor`, `config show`, `version`, completion) with JSON output and stage telemetry.
- Lenient `finalize_task_result` decoding and structured result flags for exhausted or invalid manifests.

### Changed

- Upgraded to Koog 1.1.1 and dropped the double-encoding workaround; OpenAI-compatible requests strip `tool_choice`; `scoop-ai generate <url>` is the canonical command.

### Fixed

- Blank, exhausted or invalid manifests exit with "Manifest NOT ready"; pure-reasoning responses and missing `created` fields no longer fail.

## [0.1.0] - 2026-06-16

### Added

- Three-phase LLM agent (research / analyze / generate) plus a review and refine phase producing Scoop manifests from GitHub URLs.
- Six providers (DeepSeek, OpenAI, Anthropic, Ollama, OpenRouter, OpenAI-compatible) and CLI flags configurable via environment variables.
- Download cache reuse, app name inference, token usage, typed exit codes, credential masking and progress logging.
