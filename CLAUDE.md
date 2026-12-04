# 书灯 Shudeng (reading-app) — Chinese EPUB reader for language learning (Android)

Learner: HSK 4. Read novels as EPUB, tap words for lookups, mine cards scheduled with FSRS, AI tutor via an AxonHub (Claude) proxy reached over VPN.
Full plan: `~/.claude/plans/starry-sniffing-patterson-of-06a2a8c9-de0d-40cc-903e-69175010bcef.md`.

## Layout
- `core/model`: shared data classes and interfaces. Pure JVM.
- `core/epub`, `core/text`, `core/srs`, `core/ai`: pure JVM. No Android imports.
- `data`: Room, repositories, dictionary asset, settings. `repo/Repositories.kt` is the API the features use.
- `feature/{reader,review,stats,settings}`: Compose UI.
- `ui`: shared Compose pieces: `ShudengTheme` and `Brand` palette, `LocalAppGraph`, `rememberSpeech()` (text-to-speech), and `ui.testing.FakeAppGraph`.
- `app`: wiring and navigation only. It provides `LocalAppGraph` and handles "open .epub" intents.
- `tools/jjwxc2epub`: desktop scraper that builds an EPUB. The app never fetches websites.
- `tools/build_dict.py`: builds `data/src/main/assets/cedict.db` from CC-CEDICT.

## Hard rules (machine has 15 GB RAM, many agents share it)
1. **Never run `./gradlew` directly.** Always `tools/dev/build.sh <tasks>`. It holds a machine-wide lock and waits for free RAM. Never pass `--no-daemon`, and never change `org.gradle.jvmargs`.
2. **Never start an emulator.** Use the shared one via `tools/dev/device.sh adb ...` or `tools/dev/device.sh gradle :module:connectedDebugAndroidTest`.
3. Build or test only what you own, e.g. `tools/dev/build.sh :core:srs:test`. Do not run full `build` unless you are the integrator.
4. **Contracts are frozen.** Anything marked `CONTRACT (frozen)`, plus `core/model` and `data/.../repo/Repositories.kt`, cannot be changed in signature. Implement the bodies only. If a contract must change, stop and report it in your final message.
5. Edit only the module or paths you were assigned. Do not touch the root Gradle files or the version catalog; ask in your report instead.
6. Dependencies: no new libraries beyond the version catalog without approval. Keep the app small.
7. Python tools use `tools/.venv/bin/python` (requests, beautifulsoup4 installed).
8. Network quirk: the IPv6 route to Google is very slow, so things are configured for IPv4. Gradle already sets `preferIPv4Stack`; for curl use `curl -4`.
9. Commit on your own branch with clear messages. No pushes.

## Conventions
- Kotlin, JVM target 17, minSdk 26, compileSdk 35. Package `dev.flecart.reading.<module>`.
- Tests: JUnit4. Pure JVM modules need real unit tests. Features need Compose UI tests in `androidTest`.
- UI strings: English, with Chinese where natural. The learner's level is HSK 4.
- Brand: **书灯 Shudeng / Booklamp**. Palette: ink #1B2A41, paper #F4EBD9, flame #F2A541, seal red #C0392B (used for unknown-word highlights).

## Feature UI pattern (Wave 2+)
- Get repositories with `LocalAppGraph.current`. Never cast the Application.
- Keep each frozen entry composable thin. Put the real UI in an `internal` composable or a ViewModel that takes the repositories.
- Compose UI tests wrap content in `CompositionLocalProvider(LocalAppGraph provides FakeAppGraph().apply { ... })` inside `ShudengTheme`.
- Use `Brand` colors and Material colors from `ShudengTheme`. Unknown words get `Brand.WordNew`, learning words `Brand.WordLearning`.
- `data/src/main/assets/cedict.db` is gitignored. In a worktree, symlink it from the main checkout.
