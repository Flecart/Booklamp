#!/usr/bin/env python3
"""Build data/src/main/assets/cedict.db (schema frozen in tools/DICT_SCHEMA.md).

Sources (downloaded into tools/cache/, see tools/DICT_SOURCES.md):
  * CC-CEDICT                         -> entries, pinyin, definitions   (CC BY-SA 4.0)
  * drkameleon/complete-hsk-vocabulary -> HSK 3.0 levels                (MIT)
  * fxsjy/jieba dict.txt               -> word-frequency counts -> rank (MIT)
  * pwxcoo/chinese-xinhua idiom.json   -> chengyu missing from CC-CEDICT (MIT)

Usage (from the repo root):
  tools/.venv/bin/python tools/build_dict.py
  tools/.venv/bin/python tools/build_dict.py --export-lexicon-tsv core/text/src/test/resources/lexicon_sample.tsv

Only stdlib + requests.
"""
from __future__ import annotations

import argparse
import datetime as _dt
import gzip
import json
import os
import re
import sqlite3
import sys
from dataclasses import dataclass
from typing import Iterable, Iterator

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(ROOT, "tools", "cache")
DEFAULT_OUT = os.path.join(ROOT, "data", "src", "main", "assets", "cedict.db")

CEDICT_URL = "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz"
HSK_URL = "https://raw.githubusercontent.com/drkameleon/complete-hsk-vocabulary/main/complete.json"
JIEBA_URL = "https://raw.githubusercontent.com/fxsjy/jieba/master/jieba/dict.txt"
IDIOM_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/idiom.json"

SOURCES = {
    "source": "CC-CEDICT (MDBG) " + CEDICT_URL,
    "license_cedict": "CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)",
    "source_hsk": "drkameleon/complete-hsk-vocabulary (HSK 3.0 'new-N' levels) " + HSK_URL,
    "license_hsk": "MIT",
    "source_freq": "fxsjy/jieba dict.txt word counts " + JIEBA_URL,
    "license_freq": "MIT",
    "source_idiom": "pwxcoo/chinese-xinhua idiom.json (chengyu not in CC-CEDICT) " + IDIOM_URL,
    "license_idiom": "MIT, Copyright (c) 2018 PWXCOO",
}

# ---------------------------------------------------------------------------
# Pinyin: numbered -> tone-marked. Must stay in sync with Pinyin.numberedToMarked in :core:text.
# ---------------------------------------------------------------------------

_MARKS = {
    "a": "āáǎà", "e": "ēéěè", "i": "īíǐì", "o": "ōóǒò", "u": "ūúǔù", "ü": "ǖǘǚǜ",
    "A": "ĀÁǍÀ", "E": "ĒÉĚÈ", "I": "ĪÍǏÌ", "O": "ŌÓǑÒ", "U": "ŪÚǓÙ", "Ü": "ǕǗǙǛ",
    # ê has precomposed forms only for tones 2 and 4; use combining marks for 1 and 3.
    "ê": ("ê\u0304", "ế", "ê\u030c", "ề"), "Ê": ("Ê\u0304", "Ế", "Ê\u030c", "Ề"),
}
_VOWELS = "aeiouüê"
# A syllable: letters (with u:, v, e^ spellings of ü/ê) followed by a tone digit 1-5.
_SYLLABLE_RE = re.compile(r"(?:[uU]:|[eE]\^|[A-Za-züÜêÊ])+[1-5]")


def _normalise_letters(s: str) -> str:
    return (s.replace("u:", "ü").replace("U:", "Ü").replace("v", "ü").replace("V", "Ü")
            .replace("e^", "ê").replace("E^", "Ê"))


def _mark_syllable(body: str, tone: int) -> str:
    if tone == 5:
        return body
    lower = body.lower()
    idx = -1
    for v in ("a", "e", "ê"):
        if v in lower:
            idx = lower.index(v)
            break
    if idx < 0 and "ou" in lower:
        idx = lower.index("ou")
    if idx < 0:
        for i in range(len(lower) - 1, -1, -1):
            if lower[i] in _VOWELS:
                idx = i
                break
    if idx < 0:  # m2, ng2, r5 ...: no vowel to carry the mark
        return body
    ch = body[idx]
    return body[:idx] + _MARKS[ch][tone - 1] + body[idx + 1:]


def numbered_to_marked(numbered: str) -> str:
    """'ni3 hao3' -> 'nǐ hǎo'; 'lu:4' / 'lv4' -> 'lǜ'; tone 5 = no mark; non-syllables pass through."""
    def repl(m: re.Match) -> str:
        tok = m.group(0)
        return _mark_syllable(_normalise_letters(tok[:-1]), int(tok[-1]))
    return _SYLLABLE_RE.sub(repl, numbered)


_UNMARK = {m: (base, tone + 1) for base, marks in _MARKS.items() if base in "aeiouü" for tone, m in enumerate(marks)}
_MARKED_SYLLABLE_RE = re.compile("[a-zü" + "".join(_UNMARK) + "]+")


def marked_syllable_to_numbered(syllable: str) -> str | None:
    """'nǚ' -> 'nu:3', 'ma' -> 'ma5' (CEDICT style). None unless it is lower-case letters with at most one tone mark."""
    if not _MARKED_SYLLABLE_RE.fullmatch(syllable):
        return None
    tone = 5
    letters = []
    for ch in syllable:
        if ch in _UNMARK:
            if tone != 5:
                return None
            ch, tone = _UNMARK[ch]
        letters.append(ch)
    return "".join(letters).replace("ü", "u:") + str(tone)


# ---------------------------------------------------------------------------
# CC-CEDICT parsing
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class CedictEntry:
    traditional: str
    simplified: str
    pinyin: str
    definitions: tuple[str, ...]


_LINE_RE = re.compile(r"^(\S+) (\S+) \[([^\]]*)\] /(.*)/\s*$")


def parse_cedict_line(line: str) -> CedictEntry | None:
    line = line.rstrip("\r\n")
    if not line or line.startswith("#"):
        return None
    m = _LINE_RE.match(line)
    if not m:
        return None
    trad, simp, pinyin, defs = m.groups()
    definitions = tuple(d.strip() for d in defs.split("/") if d.strip())
    if not definitions:
        return None
    return CedictEntry(trad, simp, " ".join(pinyin.split()), definitions)


def parse_cedict(lines: Iterable[str]) -> Iterator[CedictEntry]:
    for line in lines:
        e = parse_cedict_line(line)
        if e is not None:
            yield e


# ---------------------------------------------------------------------------
# Chengyu (chinese-xinhua idiom.json)
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class Idiom:
    word: str
    pinyin: str  # numbered, CEDICT style: "bu4 yuan3 wan4 li3"; clause breaks as " , "
    explanation: str


IDIOM_PREFIX = "成语: "


def _is_han(ch: str) -> bool:
    return "\u4e00" <= ch <= "\u9fff" or "\u3400" <= ch <= "\u4dbf"


def parse_idiom(item: object) -> Idiom | None:
    """One idiom.json item -> Idiom, or None if malformed. The word must be Han characters, optionally split
    into clauses by '，', and the tone-marked pinyin must have exactly one syllable per character and at least
    one tone mark (a few source readings have none at all)."""
    if not isinstance(item, dict):
        return None
    word, pinyin, explanation = item.get("word"), item.get("pinyin"), item.get("explanation")
    if not (isinstance(word, str) and isinstance(pinyin, str) and isinstance(explanation, str)):
        return None
    # split() also removes \u001f, the definitions separator.
    word, explanation = word.strip(), " ".join(explanation.split())
    if not word or not explanation or not all(_is_han(c) or c == "，" for c in word):
        return None
    # Source quirks: IPA ɡ for g, ideographic spaces, full-width or ASCII commas between clauses.
    tokens = re.sub("[，,]", " , ", pinyin.replace("ɡ", "g").replace("\u3000", " ")).lower().split()
    if len(tokens) != len(word):
        return None
    numbered = []
    for ch, tok in zip(word, tokens):
        if (ch == "，") != (tok == ","):
            return None
        if ch == "，":
            numbered.append(",")
            continue
        syllable = marked_syllable_to_numbered(tok)
        if syllable is None:
            return None
        numbered.append(re.sub("^([jqxy])u:", r"\1u", syllable))  # source sometimes writes jǜ for jù
    if all(s.endswith("5") for s in numbered if s != ","):
        return None
    return Idiom(word, " ".join(numbered), explanation)


def load_idioms(path: str) -> list[Idiom]:
    """Well-formed idioms from idiom.json, first occurrence of each word only."""
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    out: dict[str, Idiom] = {}
    for item in data:
        idiom = parse_idiom(item)
        if idiom is not None and idiom.word not in out:
            out[idiom.word] = idiom
    return list(out.values())


# ---------------------------------------------------------------------------
# HSK + frequency
# ---------------------------------------------------------------------------

def _norm_pinyin_key(p: str) -> str:
    return re.sub(r"\s+", " ", p.lower().replace("u:", "v").replace("ü", "v")).strip()


def load_hsk(path: str) -> dict[str, dict[str, int]]:
    """simplified -> {normalised numbered pinyin or '*': level}. Level from HSK 3.0 'new-N' tags (7 = 7-9)."""
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    out: dict[str, dict[str, int]] = {}
    for item in data:
        levels = [int(t.split("-")[1]) for t in item.get("level", []) if re.fullmatch(r"new-\d", t)]
        if not levels:
            continue
        level = min(min(levels), 7)
        per = out.setdefault(item["simplified"], {})
        per["*"] = min(per.get("*", 99), level)
        for form in item.get("forms", []):
            num = form.get("transcriptions", {}).get("numeric")
            if num:
                k = _norm_pinyin_key(num)
                per[k] = min(per.get(k, 99), level)
    return out


def load_jieba_ranks(path: str) -> dict[str, int]:
    """word -> rank (1 = most frequent) from jieba dict.txt 'word count tag' lines."""
    counts: list[tuple[int, str]] = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) >= 2 and parts[1].isdigit():
                counts.append((int(parts[1]), parts[0]))
    counts.sort(key=lambda t: (-t[0], t[1]))
    return {w: i + 1 for i, (_, w) in enumerate(counts)}


# ---------------------------------------------------------------------------
# Download + build
# ---------------------------------------------------------------------------

def fetch(url: str, name: str) -> str:
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return path
    import requests  # local import: unit tests don't need it
    print(f"downloading {url}", file=sys.stderr)
    r = requests.get(url, timeout=120, headers={"User-Agent": "shudeng-build-dict"})
    r.raise_for_status()
    tmp = path + ".part"
    with open(tmp, "wb") as f:
        f.write(r.content)
    os.replace(tmp, path)
    return path


SCHEMA = """
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE entries(
  id INTEGER PRIMARY KEY,
  traditional TEXT NOT NULL,
  simplified TEXT NOT NULL,
  pinyin_numbered TEXT NOT NULL,
  pinyin_marked TEXT NOT NULL,
  definitions TEXT NOT NULL,
  hsk_level INTEGER,
  freq_rank INTEGER
);
CREATE INDEX idx_entries_simplified ON entries(simplified);
CREATE INDEX idx_entries_traditional ON entries(traditional);
"""


def build(out_path: str, cedict_path: str, hsk_path: str, jieba_path: str, idiom_path: str) -> int:
    """Writes the db and returns its entry count: CC-CEDICT rows, then idioms whose word is not a CEDICT
    headword (simplified = traditional = word, since the source has no traditional form)."""
    hsk = load_hsk(hsk_path)
    ranks = load_jieba_ranks(jieba_path)
    with gzip.open(cedict_path, "rt", encoding="utf-8") as f:
        entries = list(parse_cedict(f))
    headwords = {e.simplified for e in entries} | {e.traditional for e in entries}
    # Every idiom syllable must be one CC-CEDICT uses: drops the source's typos such as 'tóon' or 'búi'.
    syllables = {s[:-1].lower() for e in entries for s in e.pinyin.split() if s[-1:].isdigit()}
    idioms = [i for i in load_idioms(idiom_path)
              if i.word not in headwords and all(s == "," or s[:-1] in syllables for s in i.pinyin.split())]

    # HSK level goes to the reading(s) matching the HSK pinyin; if no reading matches, to all readings.
    matched: set[str] = set()
    for e in entries:
        per = hsk.get(e.simplified)
        if per and _norm_pinyin_key(e.pinyin) in per:
            matched.add(e.simplified)

    def hsk_level(e: CedictEntry) -> int | None:
        per = hsk.get(e.simplified)
        if not per:
            return None
        if e.simplified in matched:
            return per.get(_norm_pinyin_key(e.pinyin))
        return per["*"]

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    tmp = out_path + ".tmp"
    if os.path.exists(tmp):
        os.remove(tmp)
    con = sqlite3.connect(tmp)
    con.executescript(SCHEMA)
    con.executemany(
        "INSERT INTO entries(traditional, simplified, pinyin_numbered, pinyin_marked, definitions, hsk_level, freq_rank)"
        " VALUES (?,?,?,?,?,?,?)",
        (
            (e.traditional, e.simplified, e.pinyin, numbered_to_marked(e.pinyin), "\u001f".join(e.definitions),
             hsk_level(e), ranks.get(e.simplified) or ranks.get(e.traditional))
            for e in entries
        ),
    )
    con.executemany(
        "INSERT INTO entries(traditional, simplified, pinyin_numbered, pinyin_marked, definitions, hsk_level, freq_rank)"
        " VALUES (?,?,?,?,?,NULL,?)",
        (
            (i.word, i.word, i.pinyin, numbered_to_marked(i.pinyin), IDIOM_PREFIX + i.explanation, ranks.get(i.word))
            for i in idioms
        ),
    )
    total = len(entries) + len(idioms)
    meta = dict(SOURCES)
    meta["built_at"] = _dt.datetime.now(_dt.timezone.utc).replace(microsecond=0).isoformat()
    meta["entries"] = str(total)
    meta["entries_idiom"] = str(len(idioms))
    con.executemany("INSERT INTO meta(key, value) VALUES (?,?)", meta.items())
    con.commit()
    con.execute("VACUUM")
    con.close()
    os.replace(tmp, out_path)
    return total


def export_lexicon_tsv(db_path: str, tsv_path: str, limit: int, with_hsk: bool = False) -> int:
    """Write the `limit` most frequent distinct simplified headwords (plus all HSK words if `with_hsk`)
    as 'word<TAB>rank' lines (rank empty when unknown)."""
    con = sqlite3.connect(db_path)
    rows = con.execute(
        "SELECT simplified, MIN(freq_rank) AS r FROM entries WHERE freq_rank IS NOT NULL"
        " GROUP BY simplified ORDER BY r, simplified LIMIT ?",
        (limit,),
    ).fetchall()
    if with_hsk:  # plus every HSK 3.0 word, so learner vocabulary is always segmentable
        seen = {w for w, _ in rows}
        extra = con.execute(
            "SELECT simplified, MIN(freq_rank) AS r FROM entries WHERE hsk_level IS NOT NULL"
            " GROUP BY simplified ORDER BY r IS NULL, r, simplified"
        ).fetchall()
        rows += [(w, r) for w, r in extra if w not in seen]
        rows.sort(key=lambda t: (t[1] is None, t[1] or 0, t[0]))
    con.close()
    os.makedirs(os.path.dirname(os.path.abspath(tsv_path)), exist_ok=True)
    with open(tsv_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("# word\tfreq_rank  (top headwords + HSK words exported from cedict.db by tools/build_dict.py;"
                " CC-CEDICT CC BY-SA 4.0, jieba counts MIT)\n")
        for w, r in rows:
            f.write(f"{w}\t{'' if r is None else r}\n")
    return len(rows)


def export_pinyin_tsv(db_path: str, tsv_path: str, limit: int) -> int:
    """Write 'numbered<TAB>marked' cross-check cases: every unusual reading plus a deterministic sample."""
    con = sqlite3.connect(db_path)
    rows = con.execute("SELECT DISTINCT pinyin_numbered, pinyin_marked FROM entries ORDER BY pinyin_numbered").fetchall()
    con.close()
    plain = re.compile(r"^(?:[A-Za-z]+[1-5] ?)+$")
    odd = [r for r in rows if not plain.match(r[0])]
    sample = rows[:: max(1, len(rows) // max(1, limit))][:limit]
    picked = sorted(set(odd) | set(sample))
    with open(tsv_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("# numbered\tmarked  (from cedict.db via tools/build_dict.py --export-pinyin-tsv)\n")
        for n, m in picked:
            f.write(f"{n}\t{m}\n")
    return len(picked)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", default=DEFAULT_OUT, help="output SQLite path (default: %(default)s)")
    ap.add_argument("--export-lexicon-tsv", metavar="PATH", help="also export top headwords as a TSV fixture")
    ap.add_argument("--export-limit", type=int, default=5000, help="rows for --export-lexicon-tsv")
    ap.add_argument("--export-no-hsk", action="store_true", help="don't add HSK words to the TSV export")
    ap.add_argument("--export-pinyin-tsv", metavar="PATH",
                    help="export numbered/marked pinyin pairs to cross-check the Kotlin Pinyin implementation")
    ap.add_argument("--skip-build", action="store_true", help="reuse an existing --out db (export only)")
    args = ap.parse_args(argv)

    if not args.skip_build:
        cedict = fetch(CEDICT_URL, "cedict.txt.gz")
        hsk = fetch(HSK_URL, "complete-hsk.json")
        jieba = fetch(JIEBA_URL, "jieba_dict.txt")
        idioms = fetch(IDIOM_URL, "xinhua_idiom.json")
        n = build(args.out, cedict, hsk, jieba, idioms)
        print(f"entries: {n}")
        print(f"file: {args.out} ({os.path.getsize(args.out) / 1e6:.1f} MB, {os.path.getsize(args.out)} bytes)")
    if args.export_lexicon_tsv:
        k = export_lexicon_tsv(args.out, args.export_lexicon_tsv, args.export_limit,
                               with_hsk=not args.export_no_hsk)
        print(f"exported {k} headwords to {args.export_lexicon_tsv}")
    if args.export_pinyin_tsv:
        k = export_pinyin_tsv(args.out, args.export_pinyin_tsv, 2000)
        print(f"exported {k} pinyin cases to {args.export_pinyin_tsv}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
