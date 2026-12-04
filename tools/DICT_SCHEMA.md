# CONTRACT (frozen): `data/src/main/assets/cedict.db` (SQLite)

Built by `tools/build_dict.py` (owner: dictionary agent), read by `:data` DictionaryRepository (owner: data agent).

```sql
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);   -- 'source','built_at','entries'
CREATE TABLE entries(
  id INTEGER PRIMARY KEY,
  traditional TEXT NOT NULL,
  simplified TEXT NOT NULL,
  pinyin_numbered TEXT NOT NULL,   -- CEDICT style: "wo3 men5"
  pinyin_marked TEXT NOT NULL,     -- "wǒ men"
  definitions TEXT NOT NULL,       -- definitions joined with '\u001f' (unit separator)
  hsk_level INTEGER,               -- HSK 3.0 level 1..7 (7 = levels 7-9) or NULL
  freq_rank INTEGER                -- 1 = most frequent word, NULL if unknown
);
CREATE INDEX idx_entries_simplified ON entries(simplified);
CREATE INDEX idx_entries_traditional ON entries(traditional);
```

- Several rows may share a `simplified` headword (different readings).
- Most rows come from CC-CEDICT (English definitions). Chengyu missing from CC-CEDICT come from chinese-xinhua (see `DICT_SOURCES.md`): one Chinese definition starting with `成语: `, `traditional` = `simplified`, `hsk_level` NULL.
- Lexicon = DISTINCT simplified headwords (plus traditional ones, so traditional-script books segment too).
- Lookups match `simplified = ? OR traditional = ?`, ordered by `freq_rank IS NULL, freq_rank`.
