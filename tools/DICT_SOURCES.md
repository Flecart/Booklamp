# Dictionary sources (`data/src/main/assets/cedict.db`)

Built by `tools/build_dict.py`; schema frozen in `tools/DICT_SCHEMA.md`. The DB is gitignored and must be rebuilt locally.

| Data | Source | License | Used for |
|---|---|---|---|
| Entries, pinyin, definitions | CC-CEDICT (MDBG export) https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz | CC BY-SA 4.0 | `entries` rows |
| HSK levels | drkameleon/complete-hsk-vocabulary `complete.json` https://github.com/drkameleon/complete-hsk-vocabulary | MIT | `hsk_level` from the HSK 3.0 (2021) `new-N` tags; `new-7` = levels 7-9. Assigned to the reading whose pinyin matches the HSK entry, or to all readings if none matches. |
| Word frequency | jieba `dict.txt` https://github.com/fxsjy/jieba (≈349k words with corpus counts) | MIT | `freq_rank` = position when jieba words are sorted by count (1 = most frequent); looked up by simplified, then traditional headword; NULL if absent. |
| Chengyu | pwxcoo/chinese-xinhua `data/idiom.json` https://github.com/pwxcoo/chinese-xinhua (≈30.9k idioms with tone-marked pinyin and a Chinese explanation) | MIT, Copyright (c) 2018 PWXCOO | Extra `entries` rows (≈23.8k) for idioms whose word is not a CC-CEDICT headword, so the segmenter keeps them whole. `definitions` = one Chinese definition `成语: <explanation>`; `traditional` = `simplified` (the source is simplified-only and no conversion is done); `pinyin_numbered` is converted from the source's tone marks and `pinyin_marked` regenerated from it; `hsk_level` NULL; `freq_rank` from jieba as above. Items are skipped when the pinyin does not have one syllable per character (and `,` per `，`), has no tone mark at all, or uses a syllable CC-CEDICT never does (source typos); `ü` after j/q/x/y is written `u` as in CC-CEDICT. |

The same source/license strings are stored in the `meta` table (`source`, `license_cedict`, `source_hsk`, `license_hsk`, `source_freq`, `license_freq`, `source_idiom`, `license_idiom`, plus `built_at`, `entries` (all rows) and `entries_idiom` (rows from chinese-xinhua)).

Attribution: because CC-CEDICT is CC BY-SA, the app's About screen must credit CC-CEDICT/MDBG and the derived `cedict.db` is shared under CC BY-SA 4.0. The MIT sources (complete-hsk-vocabulary, jieba, chinese-xinhua) require their copyright and license notice to ship with the data; for chinese-xinhua that is "Copyright (c) 2018 PWXCOO", MIT License.

## Rebuild (no Gradle needed)

```sh
cd <repo root>
tools/.venv/bin/python tools/build_dict.py            # downloads into tools/cache/ (gitignored), writes the asset
tools/.venv/bin/python -m unittest tools/test_build_dict.py -v
```

- Delete `tools/cache/*` to force fresh downloads (downloads go through `requests`; on this machine use IPv4, e.g. `curl -4 -o tools/cache/cedict.txt.gz <url>` if the download stalls; file names: `cedict.txt.gz`, `complete-hsk.json`, `jieba_dict.txt`, `xinhua_idiom.json`).
- `--out PATH` writes elsewhere. The script VACUUMs the DB at the end (≈149k entries of which ≈23.8k chengyu, ≈22 MB).
- `--export-lexicon-tsv core/text/src/test/resources/lexicon_sample.tsv` also writes the test fixture used by `:core:text` (top `--export-limit` 5000 headwords by frequency plus every HSK word; `--export-no-hsk` to skip those). Add `--skip-build` to export from an existing DB.
- `--export-pinyin-tsv core/text/src/test/resources/pinyin_cases.tsv` writes numbered/marked pinyin pairs (all unusual CEDICT readings plus a sample) that `:core:text` `PinyinCrossCheckTest` uses to keep the Kotlin `Pinyin.numberedToMarked` identical to the Python conversion. Regenerate both fixtures after changing either implementation:
  `tools/.venv/bin/python tools/build_dict.py --skip-build --export-lexicon-tsv core/text/src/test/resources/lexicon_sample.tsv --export-pinyin-tsv core/text/src/test/resources/pinyin_cases.tsv`
