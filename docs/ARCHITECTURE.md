# Architecture

## Modules

```
app ──► feature/{reader,review,stats,tutor,settings} ──► ui ──► data ──► core/{model,epub,text,srs,ai}
```

- **`core/*`** are plain Kotlin/JVM libraries with no Android imports, so their logic runs and is tested on the desktop JVM.
  - `model`: data classes shared by every layer: `Token`, `DictEntry`, `WordStatus`, `SrsState`, `CardType`, `AiConfig`, `ChatMessage`, `SkillMap`, `BookTerm`, and the `Lexicon` interface.
  - `epub`: unzips the EPUB, follows the OPF spine and takes chapter titles from `nav.xhtml` or `toc.ncx`. It turns XHTML into paragraphs of plain text with a lenient parser.
  - `text`:
    - `Segmenter`: dynamic programming over a `Lexicon` that picks the segmentation with the fewest tokens, breaking ties by lower summed frequency rank.
    - `Sentences`: sentence splitting.
    - `Coverage`: the known share of a text.
    - `PreReading`: ranks a chapter's unknown words.
    - `Pinyin`: converts numbered pinyin to tone marks.
    - `BookLexicon`: the dictionary plus one book's own terms.
  - `srs`: the FSRS-5 scheduler, a line-by-line port of py-fsrs 5.1.3 checked against test vectors generated from it.
  - `ai`:
    - `ClaudeClient`: the Messages API over OkHttp.
    - `SplitDns`.
    - The prompt templates in `resources/prompts/`.
    - `TutorProtocol`: builds prompts and parses the replies.
    - `ChapterTerms`: the AI chapter pass that finds names and idioms.
- **`data`** implements the repositories on Android:
  - Room (`reading.db`) holds the tables `books`, `chapters`, `reading_positions`, `words`, `cards`, `review_logs` and `tutor_sessions`.
  - The read-only `cedict.db` asset (see `tools/DICT_SCHEMA.md`).
  - The encrypted AI settings.
  - Backup.
  - `DataModule.create(context)` builds the `AppGraph`.
- **`ui`** holds the shared Compose pieces: `ShudengTheme` and the `Brand` palette, `LocalAppGraph`, `rememberSpeech()` (Android TTS), and `FakeAppGraph` for UI tests.
- **`feature/*`** are the Compose screens. Each reads repositories from `LocalAppGraph.current` and never from the `Application`. That lets UI tests swap in `FakeAppGraph`.
- **`app`** handles navigation, creates the graph, and handles "open .epub" intents. It contains no feature logic.

## Contracts

Development ran in waves of agents working in parallel. Before each wave the shared interfaces were written and frozen:
- every declaration marked `CONTRACT (frozen)`;
- everything in `core/model`;
- `data/.../repo/Repositories.kt`.

Implementers fill in function bodies but do not change signatures, so modules can be built and tested independently. Additions are made in a new prep commit, and they are additive: new optional parameters or new interfaces.

## Reading data flow

1. **Import.** `LibraryRepository.importEpub` parses the EPUB with `core/epub` and stores the chapters as paragraphs in Room.
2. **Segment.** The reader gets the book's `BookLexicon` from `BookLexiconRepository` (the dictionary plus the book's terms) and segments each paragraph with `Segmenter`. Stats use the same lexicon, so word counts agree between screens.
3. **Highlight.** Word statuses come from `WordRepository.statuses()` as a `Flow`. A word with no status is `NEW` and is highlighted with `Brand.WordNew`. A `LEARNING` word is highlighted with `Brand.WordLearning`.
4. **Look up.** Tapping a word opens a sheet that reads `cedict.db` (pinyin, definitions, HSK level). **Add to cards** calls `CardRepository.addCardsForWord` with the sentence the word appeared in.
5. **Coverage and pre-reading.** `Coverage.known` and `PreReading.rank` run over the same tokens. The reader shows the chapter's coverage, and stats compare each book's coverage against the 95% target.

## Learning design

### Cards and FSRS

`addCardsForWord` creates the following cards for a word. It is idempotent per word and card type.

| Card type | Prompt | Answer |
|---|---|---|
| `WORD_IN_CONTEXT` | The word highlighted in its source sentence | Meaning and pinyin |
| `CLOZE` | The source sentence with the word blanked | The word |
| `AUDIO` | The word spoken by TTS | Meaning |
| `MEANING_TO_WORD` | The definition | The word (production) |

The two sentence cards are created only when there is a source sentence.

Each review runs FSRS-5 (`core/srs`) and stores the new memory state plus a row in `review_logs`. A word becomes `KNOWN` once all its cards reach a stability of at least 21 days.

The review session interleaves cards so two cards of the same word don't follow each other. A card rated *Again* comes back in the same session if it falls due again within an hour.

### Use it (造句)

`USE_IT` is not a stored card. Words whose cards have reached a stability of at least 7 days (`useItCandidates`) are offered for sentence writing. The tutor (`prompts/use_it.md`) grades the sentence and asks for self-repair. `recordUseIt` then applies the final rating to the word's `MEANING_TO_WORD` card and logs the sentence and the feedback.

### Placement

The placement check samples words for each HSK level. A level counts as known when at least 85% of its sampled words are known. The check stops early once two levels in a row score below 50%. The highest unbroken run of known levels is applied with `markHskLevelsKnown`, which changes only words that are `NEW`.

### Tutor protocol

Prompts are Markdown templates with `{{placeholders}}`. `tutor_core.md` holds the rules shared by every tutor mode:
- Chinese at the learner's level, one question at a time.
- A 0–5 skill map, where a level must be earned with at least two independent checks.
- Spaced re-tests.
- Self-repair prompts instead of recasts (Lyster & Ranta 1997).

`chapter_talk.md` and `use_it.md` add the mode-specific instructions. `explain_sentence.md` is standalone.

Replies end with machine-readable fenced `json` blocks:

```json
{"skill_updates":[{"id":"aspect","level":3,"evidence":"Used 过 correctly unprompted"}]}
{"rating":"GOOD","final_sentence":"我恐怕赶不上末班车了。"}
```

`TutorProtocol.parse` removes recognised blocks from the end of a reply. It returns the visible text plus the skill updates and the use-it result. Malformed or unrecognised blocks stay visible. While a reply streams, `TutorProtocol.streamingText` hides everything from the first json fence onwards, so the learner never sees a half-written block.

### Per-book lexicon

Novels are full of names, places, sects and 成语 that CC-CEDICT lacks. Without them the segmenter splits a name such as 林晚舟 into single characters. `BookLexiconRepository` adds the book's terms (`BookTerm`, of kind `NAME`, `PLACE`, `GROUP`, `IDIOM` or `TERM`) from two sources:
- **Offline mining** (`ensureMined`): recurring names found once per book.
- **AI pass** (`discoverWithAi`, `ChapterTerms`): runs once for each chapter and keeps only terms that literally occur in the chapter text.

`BookLexicon` adds the terms to the segmenter's dictionary. The segmenter prefers fewer, longer tokens, so it keeps each term whole. Names (`NAME`, `PLACE`, `GROUP`) are never treated as unknown words: they get no highlight and no cards, and they are left out of coverage. `IDIOM` and `TERM` entries are ordinary words you can learn.

## AI path

```
feature ──► AiGateway (data) ──► ClaudeClient (core/ai) ──► OkHttp + SplitDns ──► {baseUrl}/v1/messages
```

- **`AiGateway`** reads the saved `AiConfig`. Its `status()` combines a three-second probe (a `max_tokens=1` request) with whether a VPN is active, giving a `NetworkHint`. The screens use that hint to show the right banner: "turn on your VPN", "check the URL", "check the key", or "set up AI".
- **`ClaudeClient`** posts Messages API requests with the `x-api-key` and `anthropic-version: 2023-06-01` headers. When the caller passes `onText`, it adds `"stream": true` and parses the server-sent events. `onText` is called on a background thread with the full text so far after each delta. The final `Result` is the same with or without streaming.
- **`SplitDns`** is an OkHttp `Dns`. It resolves `*.home.arpa` by sending a minimal A-record query straight to the VPN resolver (`10.8.0.1`). This works even when Android's Private DNS points elsewhere. If that query fails, and for all other names, it uses the system resolver.
- **TLS:** `network_security_config.xml` trusts the bundled private root CA only for `home.arpa`, and allows cleartext only to the emulator host alias `10.0.2.2` and to localhost.
- **Key storage:** the API key is encrypted with AES-256-GCM under a non-exportable Android Keystore key. Backups never include it.
