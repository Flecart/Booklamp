<p align="center"><img src="docs/logo.svg" width="128" alt="书灯 Shudeng logo"></p>

# 书灯 Shudeng (Booklamp)

An Android EPUB reader for learners of Chinese who want to read real novels. Tap any word to look it up in CC-CEDICT and see its HSK 3.0 level. Words you don't know yet and words you are still learning are highlighted in the text. A word you add to review becomes flashcards built from the sentence you met it in, and the cards are scheduled with FSRS-5 spaced repetition. Before each chapter the app suggests the unknown words worth learning first, and it tracks how much of the book you already know against a 95% coverage target. A short placement check marks the HSK words you already know, so you don't start from zero. The AI features are optional and go through your own Anthropic-compatible endpoint:
- **Explain this sentence**, with follow-up questions.
- **Chapter talk 聊章节**, a Socratic tutor that prompts you to correct your own mistakes and keeps a skill map.
- **造句 use-it practice**, where you write your own sentence with a word you are learning.

Replies stream in as they are written. Each book also gets its own lexicon of character names, places and 成语, found offline and refined by an optional AI pass over each chapter. Everything except the AI features works offline, and your progress can be backed up to a single file and restored.

Bring your own DRM-free EPUB: the app never downloads books or fetches websites. For web novels on 晋江文学城 (jjwxc.net), a separate desktop script, [`tools/jjwxc2epub`](tools/jjwxc2epub/README.md), turns a novel's **free** chapters into an EPUB for your own reading. It skips paid chapters, has no login and does not get around the paywall. Please don't share the books it makes.

## Screenshots

| Placement | Reader | Word lookup | Explain |
|---|---|---|---|
| ![Placement check](docs/screenshots/placement.png) | ![Reader: names and chengyu stay whole; unknown words in red](docs/screenshots/reader.png) | ![Word sheet for a sect name found by the AI pass](docs/screenshots/word.png) | ![Explain sentence: streamed reply with follow-up chips](docs/screenshots/explain.png) |

The sample book in the screenshots is original text written for this README.

## Features

- **Reader.** Imports EPUB 2/3 (open a `.epub` from any file manager, or import it in the library). Word segmentation runs on the device. Unknown words are highlighted in seal red and learning words in flame orange. Optional pinyin appears over unknown words, and font size is adjustable. Your reading position is saved for each book.
- **Lookup.** Tap a word to see its pinyin, definitions, HSK level and a text-to-speech button. Add it to your cards, or mark it known or ignored.
- **Pre-reading.** Each chapter opens with the most useful unknown words in it, ranked by how often they occur in the chapter and how common they are overall.
- **Coverage.** Stats show the share of a book's words you know against the 95% target, your reviews per day and your streak.
- **Cards and review.** Each word gets up to four cards: the word in its source sentence, a cloze of that sentence, audio, and meaning to word. All are scheduled with FSRS-5. A word counts as known once every one of its cards has a stability of at least 21 days.
- **造句 Use it.** Once a word is mature (stability of at least 7 days), you write your own sentence with it. The tutor grades the sentence and asks you to repair errors yourself, and the rating is applied to the word's production card.
- **Chapter talk.** A conversation in Chinese about the chapter you just read, aimed at your level. It re-tests words you have due and updates a 0–5 skill map, covering areas such as aspect 了/过/着, complements, 把/被 and connectives.
- **Placement check.** A quick "do you know this word?" quiz, HSK level by level, that marks the levels you have mastered as known. You can redo it from Settings.
- **Backup.** Export all learning data (database and reader settings) to a zip and restore it on another phone. The AI key is never included.

## Research basis

- **Spaced repetition: FSRS-5.** The scheduler is a port of [py-fsrs](https://github.com/open-spaced-repetition/py-fsrs) 5.1.3 with its default weights. Ye, J., Su, J., & Cao, Y. (2022). A stochastic shortest path algorithm for optimizing spaced repetition scheduling. *Proceedings of KDD '22*, 4381–4390.
- **Lexical coverage.** Hu, M., & Nation, I. S. P. (2000). Unknown vocabulary density and reading comprehension. *Reading in a Foreign Language, 13*(1), 403–430. Adequate unassisted comprehension of fiction needed about 98% known words, and at 95% only some readers managed. Shudeng treats 95% as the floor for comfortable reading with lookups, and uses pre-reading and tap-to-look-up to close the rest of the gap.
- **Prompts, not recasts.** Lyster, R., & Ranta, L. (1997). Corrective feedback and learner uptake. *Studies in Second Language Acquisition, 19*(1), 37–66. Prompts that lead learners to repair their own errors produced more repair than recasts did. The tutor therefore points at the error and asks a narrower question instead of rewriting your sentence.
- **Involvement load.** Laufer, B., & Hulstijn, J. (2001). Incidental vocabulary acquisition in a second language: The construct of task-induced involvement. *Applied Linguistics, 22*(1), 1–26. Writing your own sentence with a word (造句) carries a higher involvement load than recognising the word, so use-it practice drives production-card scheduling.

## Building

Requirements:
- JDK 17.
- Android SDK with platform 35. Point `local.properties` at it with `sdk.dir=...`, or set `ANDROID_HOME`.
- Python 3 with `requests`, to build the dictionary.

The dictionary database is not committed (it is generated, about 22 MB). Build it once before the first Gradle build:

```sh
python3 -m venv tools/.venv
tools/.venv/bin/pip install requests
tools/.venv/bin/python tools/build_dict.py      # downloads the sources and writes data/src/main/assets/cedict.db
```

See [tools/DICT_SOURCES.md](tools/DICT_SOURCES.md) and [tools/DICT_SCHEMA.md](tools/DICT_SCHEMA.md) for the sources and the schema.

Then build and install:

```sh
./gradlew assembleDebug                  # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                   # onto a connected device or emulator
```

`tools/dev/*.sh` are wrappers for the maintainer's shared build machine: they serialise Gradle runs and share one emulator between agents. Normal contributors can ignore them and use `./gradlew` directly.

## AI setup

The AI features call the [Anthropic Messages API](https://docs.anthropic.com/en/api/messages) through an endpoint you control. Configure it in **Settings → AI**:

| Field | Meaning |
|---|---|
| Base URL | The app sends `POST {base URL}/v1/messages` |
| API key | Sent as the `x-api-key` header, with `anthropic-version: 2023-06-01` |
| Model | Any model your endpoint serves (default `claude-sonnet-5-5`) |
| Max tokens | Reply length cap |

**Test connection** sends a one-token request and reports whether the endpoint is reachable, whether the key was accepted, and whether a VPN is active. Streaming uses server-sent events (`"stream": true`). Any Anthropic-compatible endpoint works, for example `https://api.anthropic.com` with your own key, or a self-hosted proxy.

### Reference setup

The defaults reflect the maintainer's home setup:
- An AxonHub proxy at `https://axon.home.arpa/anthropic`, behind a Caddy server using `tls internal`.
- The phone reaches it over a WireGuard VPN, so the app shows "turn on your VPN" hints when the endpoint can't be reached.

Three pieces of code support this setup:

- **Split DNS** (`core/ai/.../SplitDns.kt`). Names under `home.arpa` are resolved by querying the VPN's DNS server, `10.8.0.1:53`, directly. If that fails, the app uses the phone's normal resolver. All other names always use the normal resolver.
- **Private CA** (`app/src/main/res/raw/home_arpa_ca.crt`). The bundled Caddy root certificate is trusted only for `*.home.arpa`, as set in `app/src/main/res/xml/network_security_config.xml`.
- **Cleartext HTTP** is blocked everywhere except `10.0.2.2` and `localhost`, for a proxy on the development host as seen from the emulator. The "Use emulator dev URL" button fills in `http://10.0.2.2:8090/anthropic`.

### Adapting it

- **Public HTTPS endpoint** (for example `api.anthropic.com`, or a proxy with a publicly trusted certificate). Enter its base URL and key. No code changes are needed: split DNS and the bundled CA apply only to `home.arpa`.
- **Proxy on your LAN or VPN with its own CA.** Replace `home_arpa_ca.crt` with your root certificate, which is public. Change the `home.arpa` domain in `network_security_config.xml` to your domain.
- **Your own private DNS zone over a VPN.** Either let the VPN profile's DNS resolve it, or change the `SplitDns` defaults (`server`, `domain`) in `core/ai`.
- **Plain HTTP on the LAN.** Add the host to the cleartext `domain-config` in `network_security_config.xml`. Prefer HTTPS where you can.

No API key or private key is stored in this repository. The repository contains only a public CA certificate.

## Privacy

- No analytics, telemetry, ads or crash reporting. The only network code is the AI client.
- Books, words, cards and reviews stay on the device in a local database.
- Your API key is encrypted with an AES-GCM key held in the Android Keystore, and it is never written to backups.
- Text leaves the device only for the AI features, and it goes only to the base URL you configured:
  - **Explain:** the sentence and its paragraph, plus any follow-up questions you ask.
  - **Chapter talk:** a chapter excerpt, your due words, your skill map and your messages.
  - **造句:** the word and your sentences.
  - **AI chapter pass for the book lexicon:** the book and chapter titles, the chapter text, and the terms found so far.
- With AI unconfigured, nothing is sent.
- Text-to-speech uses the Android TTS engine installed on your phone.

## Project layout

| Module | Contents |
|---|---|
| `core/model` | Shared data classes and interfaces (pure JVM) |
| `core/epub` | EPUB parsing to chapters and paragraphs (pure JVM) |
| `core/text` | Segmenter, sentence splitting, coverage, pre-reading ranking, pinyin, per-book lexicon (pure JVM) |
| `core/srs` | FSRS-5 scheduler (pure JVM) |
| `core/ai` | Messages API client with streaming, split DNS, tutor prompts and the reply protocol (pure JVM) |
| `data` | Room database, repositories, dictionary asset, encrypted AI settings, backup |
| `ui` | Theme and `Brand` palette, `LocalAppGraph`, text-to-speech, test fakes |
| `feature/reader` | Library, reader, word and explain sheets |
| `feature/review` | Review session and 造句 use-it |
| `feature/stats` | Coverage, reviews and streak |
| `feature/tutor` | Placement check and chapter talk |
| `feature/settings` | AI, reading, learning data, about and licenses |
| `app` | Navigation, dependency wiring, "open .epub" intents |
| `tools` | `build_dict.py` (dictionary builder), `jjwxc2epub` (free web-novel chapters to EPUB, personal use) and dev scripts |

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the data flow and the learning design.

## Testing

```sh
./gradlew test                          # JVM unit tests (core modules, view-model logic)
./gradlew connectedDebugAndroidTest     # Compose UI and Room tests on a device or emulator
tools/.venv/bin/python -m unittest tools/test_build_dict.py
```

Two instrumented tests in `app` skip themselves when their input is missing:
- `RealModulesOnDeviceTest.realEpubImportsOnDevice` needs the maintainer's sample EPUB in `out/`.
- `LiveAxonHubTest` runs only when it is given an `axonhubKey` instrumentation argument.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). [CLAUDE.md](CLAUDE.md) is the guide for AI coding agents working in this repository.

## License

The source code is licensed under the [Apache License 2.0](LICENSE).

The generated dictionary database (`cedict.db`) is derived from [CC-CEDICT](https://www.mdbg.net/chinese/dictionary?page=cc-cedict) by MDBG. It is licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), so APKs that bundle it ship that file under CC BY-SA 4.0. The HSK levels come from [complete-hsk-vocabulary](https://github.com/drkameleon/complete-hsk-vocabulary) (MIT), word frequencies from [jieba](https://github.com/fxsjy/jieba) (MIT), and the 成语 list from [chinese-xinhua](https://github.com/pwxcoo/chinese-xinhua) (MIT). See [NOTICE](NOTICE) for the full attributions. The app shows the same credits under **Settings → About & licenses**.
