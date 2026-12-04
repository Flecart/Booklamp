"""Unit tests for tools/build_dict.py. Run: tools/.venv/bin/python -m unittest tools/test_build_dict.py -v"""
import gzip
import json
import os
import sqlite3
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_dict as bd  # noqa: E402


class PinyinTest(unittest.TestCase):
    def check(self, numbered, marked):
        self.assertEqual(bd.numbered_to_marked(numbered), marked, numbered)

    def test_basic(self):
        self.check("ni3 hao3", "nǐ hǎo")
        self.check("wo3 men5", "wǒ men")
        self.check("zhong1 guo2", "zhōng guó")

    def test_placement_rules(self):
        self.check("hao3", "hǎo")      # a wins
        self.check("xie4", "xiè")      # e wins
        self.check("dou1", "dōu")      # ou -> o
        self.check("gui4", "guì")      # otherwise last vowel
        self.check("liu2", "liú")
        self.check("shui3", "shuǐ")
        self.check("huo3", "huǒ")
        self.check("er2", "ér")

    def test_umlaut(self):
        self.check("lu:4", "lǜ")
        self.check("nv3", "nǚ")
        self.check("lu:e4", "lüè")
        self.check("Lu:3", "Lǚ")
        self.check("nu:5", "nü")

    def test_neutral_and_capitals(self):
        self.check("ma5", "ma")
        self.check("Bei3 jing1", "Běi jīng")
        self.check("A1 la1 bo2", "Ā lā bó")
        self.check("Ou1 zhou1", "Ōu zhōu")
        self.check("E2", "É")

    def test_passthrough(self):
        self.check("san1 D da3 yin4", "sān D dǎ yìn")
        self.check("xx5", "xx")
        self.check("m2", "m")
        self.check("hua4 r5", "huà r")
        self.check("Ka3 la1 · O1", "Kǎ lā · Ō")
        self.check("", "")
        self.check("ê1 e^4", "ê̄ ề")


class CedictParseTest(unittest.TestCase):
    def test_line(self):
        e = bd.parse_cedict_line("我們 我们 [wo3 men5] /we; us; ourselves; our/\n")
        self.assertEqual(e, bd.CedictEntry("我們", "我们", "wo3 men5", ("we; us; ourselves; our",)))

    def test_multiple_definitions(self):
        e = bd.parse_cedict_line("北京 北京 [Bei3 jing1] /Beijing, capital of the People's Republic of China/abbr. for 北京市/")
        self.assertEqual(e.definitions, ("Beijing, capital of the People's Republic of China", "abbr. for 北京市"))
        self.assertEqual(e.pinyin, "Bei3 jing1")

    def test_comments_and_garbage(self):
        self.assertIsNone(bd.parse_cedict_line("# CC-CEDICT"))
        self.assertIsNone(bd.parse_cedict_line("#! version=1"))
        self.assertIsNone(bd.parse_cedict_line(""))
        self.assertIsNone(bd.parse_cedict_line("not a valid line"))

    def test_crlf_and_umlaut(self):
        e = bd.parse_cedict_line("綠 绿 [lu:4] /green/\r\n")
        self.assertEqual(e.simplified, "绿")
        self.assertEqual(bd.numbered_to_marked(e.pinyin), "lǜ")

    def test_parse_many(self):
        lines = ["# header", "你好 你好 [ni3 hao3] /hello/hi/", "bad", "好 好 [hao3] /good/"]
        self.assertEqual([e.simplified for e in bd.parse_cedict(lines)], ["你好", "好"])


class BuildTest(unittest.TestCase):
    def test_build_small(self):
        with tempfile.TemporaryDirectory() as d:
            ced = os.path.join(d, "c.txt.gz")
            with gzip.open(ced, "wt", encoding="utf-8") as f:
                f.write("# c\n我們 我们 [wo3 men5] /we/us/\n行 行 [xing2] /to walk/OK/\n行 行 [hang2] /row/\n"
                        "犇 犇 [ben1] /(of cattle) to stampede/\n")
            hsk = os.path.join(d, "h.json")
            with open(hsk, "w", encoding="utf-8") as f:
                json.dump([
                    {"simplified": "我们", "level": ["new-1", "old-1"],
                     "forms": [{"transcriptions": {"numeric": "wo3 men5"}}]},
                    {"simplified": "行", "level": ["new-8"], "forms": [{"transcriptions": {"numeric": "hang2"}}]},
                ], f)
            jb = os.path.join(d, "j.txt")
            with open(jb, "w", encoding="utf-8") as f:
                f.write("行 50 v\n我们 100 r\n")
            out = os.path.join(d, "out.db")
            self.assertEqual(bd.build(out, ced, hsk, jb), 4)
            con = sqlite3.connect(out)
            rows = con.execute("SELECT simplified, pinyin_numbered, pinyin_marked, definitions, hsk_level, freq_rank "
                               "FROM entries ORDER BY id").fetchall()
            self.assertEqual(rows[0], ("我们", "wo3 men5", "wǒ men", "we\u001fus", 1, 1))
            self.assertEqual(rows[1][4], None)  # xing2 does not match the HSK reading
            self.assertEqual(rows[2][4], 7)     # hang2 matches; new-8 clamps to 7
            self.assertEqual(rows[2][5], 2)
            self.assertEqual(rows[3][4:], (None, None))
            meta = dict(con.execute("SELECT key, value FROM meta"))
            self.assertEqual(meta["entries"], "4")
            self.assertIn("built_at", meta)
            self.assertIn("CC-CEDICT", meta["source"])
            con.close()
            tsv = os.path.join(d, "lex.tsv")
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 10), 2)
            with open(tsv, encoding="utf-8") as f:
                self.assertEqual([l for l in f.read().splitlines() if not l.startswith("#")], ["我们\t1", "行\t2"])
            # limit 1 + HSK words: 行 is HSK so it is still exported.
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 1, with_hsk=True), 2)
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 1), 1)
            pin = os.path.join(d, "pin.tsv")
            self.assertGreaterEqual(bd.export_pinyin_tsv(out, pin, 10), 3)
            with open(pin, encoding="utf-8") as f:
                self.assertIn("wo3 men5\twǒ men", f.read())


if __name__ == "__main__":
    unittest.main()
