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


class MarkedToNumberedTest(unittest.TestCase):
    def check(self, marked, numbered):
        self.assertEqual(bd.marked_syllable_to_numbered(marked), numbered, marked)

    def test_tones(self):
        self.check("bù", "bu4")
        self.check("yuǎn", "yuan3")
        self.check("wàn", "wan4")
        self.check("lǐ", "li3")
        self.check("zhōng", "zhong1")
        self.check("guó", "guo2")
        self.check("ma", "ma5")

    def test_umlaut_uses_cedict_spelling(self):
        self.check("nǚ", "nu:3")
        self.check("lǜ", "lu:4")
        self.check("lüè", "lu:e4")
        self.check("lü", "lu:5")

    def test_rejects_non_syllables(self):
        for bad in ("", "diu1", "guī@jì", "zhuā?ěr", "Bù", "hǎoà", "ê"):
            self.assertIsNone(bd.marked_syllable_to_numbered(bad), bad)

    def test_round_trip(self):
        for marked in ("bù yuǎn wàn lǐ", "xiān xuè lín lí", "nǚ lǜ lüè", "yī bù zuò , èr bù xiū"):
            numbered = " ".join(t if t == "," else bd.marked_syllable_to_numbered(t) for t in marked.split())
            self.assertEqual(bd.numbered_to_marked(numbered), marked)


class IdiomParseTest(unittest.TestCase):
    def item(self, word, pinyin, explanation="解释。"):
        return {"word": word, "pinyin": pinyin, "explanation": explanation, "derivation": "", "example": ""}

    def test_plain(self):
        self.assertEqual(bd.parse_idiom(self.item("不远万里", "bù yuǎn wàn lǐ", " 不以万里为远。\n形容不怕路途遥远。")),
                         bd.Idiom("不远万里", "bu4 yuan3 wan4 li3", "不以万里为远。 形容不怕路途遥远。"))

    def test_source_quirks(self):
        self.assertEqual(bd.parse_idiom(self.item("闭目塞听", "bì mù sè tīnɡ")).pinyin, "bi4 mu4 se4 ting1")
        self.assertEqual(bd.parse_idiom(self.item("一传十，十传百", "yī chuán shí，shí chuán bǎi")).pinyin,
                         "yi1 chuan2 shi2 , shi2 chuan2 bai3")
        self.assertEqual(bd.parse_idiom(self.item("八仙过海，各显神通", "bā xiān guò hǎi,\u3000gè xiǎn shén tōng")).pinyin,
                         "ba1 xian1 guo4 hai3 , ge4 xian3 shen2 tong1")
        self.assertEqual(bd.parse_idiom(self.item("陈师鞠旅", "chén shī jǖ lǚ")).pinyin, "chen2 shi1 ju1 lu:3")
        self.assertEqual(bd.parse_idiom(self.item("打鸭子上架", "dǎ yā zi shàng jià")).pinyin, "da3 ya1 zi5 shang4 jia4")

    def test_definition_separator_is_removed(self):
        self.assertEqual(bd.parse_idiom(self.item("不远万里", "bù yuǎn wàn lǐ", "甲\u001f乙")).explanation, "甲 乙")

    def test_malformed(self):
        for item in (
            None, "不远万里", {"word": "不远万里"},
            self.item("不远万里", "bù yuǎn wàn"),            # truncated reading
            self.item("沧横流", "cāng hǎi héng liú"),        # word lost a character
            self.item("丢魂丧胆", "diu1 hún sàng dǎn"),      # digits
            self.item("玄龟积玉", "xuán guī@jì yú"),
            self.item("以狸致鼠、以冰致绳", "yǐ lí zhì shǔ、yǐ bīng zhì shéng"),
            self.item("兵藏武库，马入华山", "bīng cáng wǔ kù mǎ rù huà shān"),  # comma missing in pinyin
            self.item("不远万里", "bù yuǎn wàn lǐ", "  "),
            self.item("ABCD", "a b c d"),
            self.item("水中捉月", "shui zhong zhuo yue"),          # no tone marks at all
        ):
            self.assertIsNone(bd.parse_idiom(item), item)

    def test_load_keeps_first_of_duplicates(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "idiom.json")
            with open(path, "w", encoding="utf-8") as f:
                json.dump([self.item("不远万里", "bù yuǎn wàn lǐ", "一"), {"word": 1},
                           self.item("不远万里", "bù yuǎn wàn lǐ", "二")], f)
            self.assertEqual([i.explanation for i in bd.load_idioms(path)], ["一"])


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
                        "犇 犇 [ben1] /(of cattle) to stampede/\n"
                        # Syllables for the idioms below (only syllables CC-CEDICT uses are accepted).
                        "千里 千里 [qian1 li3] /a long way/\n迢迢 迢迢 [tiao2 tiao2] /far away/\n"
                        "綠林 绿林 [Lu:4 lin2] /greenwood/\n好漢 好汉 [hao3 han4] /hero/\n"
                        "操戈 操戈 [cao1 ge1] /to take up arms/\n同室 同室 [tong2 shi4] /same room/\n")
            hsk = os.path.join(d, "h.json")
            with open(hsk, "w", encoding="utf-8") as f:
                json.dump([
                    {"simplified": "我们", "level": ["new-1", "old-1"],
                     "forms": [{"transcriptions": {"numeric": "wo3 men5"}}]},
                    {"simplified": "行", "level": ["new-8"], "forms": [{"transcriptions": {"numeric": "hang2"}}]},
                ], f)
            jb = os.path.join(d, "j.txt")
            with open(jb, "w", encoding="utf-8") as f:
                f.write("行 50 v\n我们 100 r\n千里迢迢 3 i\n")
            idi = os.path.join(d, "i.json")
            with open(idi, "w", encoding="utf-8") as f:
                json.dump([
                    {"word": "我们", "pinyin": "wǒ men", "explanation": "already in CEDICT"},
                    {"word": "千里迢迢", "pinyin": "qiān lǐ tiáo tiáo", "explanation": "形容路途遥远。"},
                    {"word": "绿林好汉", "pinyin": "lǜ lín hǎo hàn", "explanation": "泛指聚集山林的人。"},
                    {"word": "操戈同室", "pinyin": "cāo gē tóon shì", "explanation": "typo: no such syllable"},
                    {"word": "不远万里", "pinyin": "bù yuǎn", "explanation": "malformed"},
                ], f)
            out = os.path.join(d, "out.db")
            self.assertEqual(bd.build(out, ced, hsk, jb, idi), 12)
            con = sqlite3.connect(out)
            rows = con.execute("SELECT simplified, pinyin_numbered, pinyin_marked, definitions, hsk_level, freq_rank "
                               "FROM entries ORDER BY id").fetchall()
            self.assertEqual(rows[0], ("我们", "wo3 men5", "wǒ men", "we\u001fus", 1, 1))
            self.assertEqual(rows[1][4], None)  # xing2 does not match the HSK reading
            self.assertEqual(rows[2][4], 7)     # hang2 matches; new-8 clamps to 7
            self.assertEqual(rows[2][5], 2)
            self.assertEqual(rows[3][4:], (None, None))
            self.assertEqual(rows[10], ("千里迢迢", "qian1 li3 tiao2 tiao2", "qiān lǐ tiáo tiáo", "成语: 形容路途遥远。",
                                       None, 3))
            self.assertEqual(rows[11], ("绿林好汉", "lu:4 lin2 hao3 han4", "lǜ lín hǎo hàn", "成语: 泛指聚集山林的人。",
                                       None, None))
            self.assertEqual(con.execute("SELECT DISTINCT traditional = simplified FROM entries WHERE id > 10").fetchall(),
                             [(1,)])
            meta = dict(con.execute("SELECT key, value FROM meta"))
            self.assertEqual(meta["entries"], "12")
            self.assertEqual(meta["entries_idiom"], "2")
            self.assertEqual(meta["license_idiom"], "MIT, Copyright (c) 2018 PWXCOO")
            self.assertIn("built_at", meta)
            self.assertIn("CC-CEDICT", meta["source"])
            con.close()
            tsv = os.path.join(d, "lex.tsv")
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 10), 3)
            with open(tsv, encoding="utf-8") as f:
                self.assertEqual([l for l in f.read().splitlines() if not l.startswith("#")],
                                 ["我们\t1", "行\t2", "千里迢迢\t3"])
            # limit 1 + HSK words: 行 is HSK so it is still exported.
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 1, with_hsk=True), 2)
            self.assertEqual(bd.export_lexicon_tsv(out, tsv, 1), 1)
            pin = os.path.join(d, "pin.tsv")
            # The limit exceeds the fixture's row count, so the stride sample keeps every row (我们 included).
            self.assertGreaterEqual(bd.export_pinyin_tsv(out, pin, 100), 3)
            with open(pin, encoding="utf-8") as f:
                self.assertIn("wo3 men5\twǒ men", f.read())


if __name__ == "__main__":
    unittest.main()
