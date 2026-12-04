# Contributing

Thanks for helping. Keep changes small and focused.

- **Setup.** Follow "Building" in the [README](README.md). Build the dictionary with `tools/build_dict.py` before your first Gradle build.
- **Style.**
  - Kotlin with a JVM 17 target.
  - Packages under `dev.flecart.reading.<module>`.
  - Follow the code style around your change.
  - Write KDoc for behaviour that isn't obvious.
  - Don't leave dead code.
- **Layers.**
  - `core/*` stays pure JVM, with no Android imports.
  - Features get repositories from `LocalAppGraph.current`.
  - UI colours come from `ShudengTheme` and `Brand`.
- **Contracts.** Declarations marked `CONTRACT (frozen)`, `core/model` and `data/.../repo/Repositories.kt` are the shared API between modules. Discuss signature changes in an issue first.
- **Tests.**
  - JUnit4.
  - Pure JVM modules need real unit tests (`./gradlew :core:text:test`).
  - Features need Compose UI tests in `androidTest` that use `FakeAppGraph` (`./gradlew :feature:reader:connectedDebugAndroidTest`).
- **Dependencies.** Keep the APK small, and open an issue before adding a library.
- **Content.** Don't commit copyrighted books or text, API keys, or the generated `cedict.db`.
- **License.** Contributions are accepted under the [Apache License 2.0](LICENSE).

AI coding agents should also read [CLAUDE.md](CLAUDE.md). Its `tools/dev/*.sh` rules apply to the maintainer's shared build machine.
