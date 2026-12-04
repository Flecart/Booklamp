"""Unit tests for jjwxc2epub (no network).

Run: tools/.venv/bin/python -m unittest discover -s tools/jjwxc2epub
"""

import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import jjwxc2epub as j  # noqa: E402

FIX = HERE / "fixtures"
NS = {
    "opf": "http://www.idpf.org/2007/opf",
    "dc": "http://purl.org/dc/elements/1.1/",
    "x": "http://www.w3.org/1999/xhtml",
    "ncx": "http://www.daisy.org/z3986/2005/ncx/",
    "c": "urn:oasis:names:tc:opendocument:xmlns:container",
}
# 1x1 PNG
PNG = bytes.fromhex(
    "89504e470d0a1a0a0000000d4948445200000001000000010806000000"
    "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082"
)


def load(name: str) -> str:
    # Fixtures are stored as raw GB18030 bytes, like the live site.
    return j.decode((FIX / name).read_bytes())


class ParseIndexTest(unittest.TestCase):
    def setUp(self):
        self.novel = j.parse_index(load("index_8771112.html"), "8771112")

    def test_metadata(self):
        self.assertEqual(self.novel.title, "山主之女")
        self.assertEqual(self.novel.author, "藤萝为枝")
        self.assertTrue(self.novel.description.startswith("升平十四年冬"))
        self.assertIn("8771112", self.novel.cover_url)
        self.assertTrue(self.novel.cover_url.startswith("http"))

    def test_free_vs_vip(self):
        chs = self.novel.chapters
        self.assertEqual([c.number for c in chs], [1, 2, 19, 20])
        self.assertEqual([c.vip for c in chs], [False, False, True, True])
        self.assertEqual(chs[0].title, "王朝叛臣")
        self.assertEqual(chs[0].url, "https://www.jjwxc.net/onebook.php?novelid=8771112&chapterid=1")
        # VIP title must not pick up the "[VIP]" marker anchor.
        self.assertEqual(chs[2].title, "回门")
        self.assertIsNone(chs[2].url)
        self.assertEqual(j.vip_label(chs[2]), "第19章 回门（VIP，未收录）")

    def test_parse_novel_id(self):
        self.assertEqual(j.parse_novel_id("8771112"), "8771112")
        self.assertEqual(
            j.parse_novel_id("https://www.jjwxc.net/onebook.php?novelid=8771112&chapterid=3"), "8771112"
        )
        with self.assertRaises(ValueError):
            j.parse_novel_id("https://example.com/")


class ExtractBodyTest(unittest.TestCase):
    def test_paragraphs(self):
        paras = j.extract_body(load("chapter_8771112_1.html"))
        self.assertEqual(len(paras), 4)
        self.assertEqual(paras[0], "湛云葳也没想到自己直到死前，反复惦念的，竟然是那一日。")
        self.assertEqual(paras[1], "那是升平十四年，一个隆冬。")
        for p in paras:
            self.assertNotIn("　", p)
            self.assertEqual(p, p.strip())

    def test_drops_chrome_and_notes(self):
        text = "".join(j.extract_body(load("chapter_8771112_1.html")))
        for junk in ("添加书签", "投诉", "插入书签", "作者有话说", "新文开啦", "读者评论", "王朝叛臣", "晋江"):
            self.assertNotIn(junk, text)

    def test_missing_body_raises(self):
        with self.assertRaises(ValueError):
            j.extract_body("<html><body><p>请登录</p></body></html>")
        with self.assertRaises(ValueError):
            j.extract_body('<div id="paragraph_comment_content"> <br><br> </div>')


class EpubTest(unittest.TestCase):
    def build(self, cover=PNG):
        novel = j.parse_index(load("index_8771112.html"), "8771112")
        chapters = {}
        for ref in novel.chapters:
            if not ref.vip:
                chapters[ref.number] = j.Chapter(ref, ["第一段 <&> \"引号\"", "第二段\x01"])
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        out = Path(tmp.name) / "book.epub"
        j.build_epub(novel, chapters, out, cover=cover, modified="2026-01-01T00:00:00Z")
        return zipfile.ZipFile(out)

    def test_zip_layout(self):
        z = self.build()
        infos = z.infolist()
        self.assertEqual(infos[0].filename, "mimetype")
        self.assertEqual(infos[0].compress_type, zipfile.ZIP_STORED)
        self.assertEqual(z.read("mimetype"), b"application/epub+zip")
        names = set(z.namelist())
        for n in ("META-INF/container.xml", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx",
                  "OEBPS/chapter0001.xhtml", "OEBPS/chapter0002.xhtml", "OEBPS/vip.xhtml",
                  "OEBPS/images/cover.png", "OEBPS/cover.xhtml"):
            self.assertIn(n, names)
        # VIP chapters have no content file.
        self.assertNotIn("OEBPS/chapter0019.xhtml", names)
        self.assertNotIn("OEBPS/chapter0020.xhtml", names)

    def test_all_xml_well_formed(self):
        z = self.build()
        for n in z.namelist():
            if n.endswith((".xml", ".opf", ".xhtml", ".ncx")):
                ET.fromstring(z.read(n))  # raises on malformed XML

    def test_opf(self):
        z = self.build()
        c = ET.fromstring(z.read("META-INF/container.xml"))
        self.assertEqual(c.find(".//c:rootfile", NS).get("full-path"), "OEBPS/content.opf")
        opf = ET.fromstring(z.read("OEBPS/content.opf"))
        self.assertEqual(opf.get("version"), "3.0")
        md = opf.find("opf:metadata", NS)
        self.assertEqual(md.find("dc:title", NS).text, "山主之女")
        self.assertEqual(md.find("dc:creator", NS).text, "藤萝为枝")
        self.assertEqual(md.find("dc:language", NS).text, "zh-CN")
        ident = md.find("dc:identifier", NS)
        self.assertEqual(ident.get("id"), opf.get("unique-identifier"))
        self.assertTrue(md.find("dc:description", NS).text.startswith("升平十四年冬"))
        items = {i.get("id"): i for i in opf.find("opf:manifest", NS)}
        self.assertEqual(items["nav"].get("properties"), "nav")
        self.assertEqual(items["cover-image"].get("properties"), "cover-image")
        for i in items.values():
            self.assertIn("OEBPS/" + i.get("href"), z.namelist())
        spine = [r.get("idref") for r in opf.find("opf:spine", NS)]
        self.assertEqual(spine, ["cover", "titlepage", "c0001", "c0002", "vip"])
        ncx = ET.fromstring(z.read("OEBPS/toc.ncx"))
        uid = ncx.find("ncx:head/ncx:meta[@name='dtb:uid']", NS).get("content")
        self.assertEqual(uid, ident.text)

    def test_chapter_and_nav(self):
        z = self.build()
        ch = ET.fromstring(z.read("OEBPS/chapter0001.xhtml"))
        self.assertEqual(ch.get("lang"), "zh-CN")
        self.assertEqual(ch.find(".//x:h2", NS).text, "王朝叛臣")
        ps = [p.text for p in ch.findall(".//x:body/x:p", NS)]
        self.assertEqual(ps, ["第一段 <&> \"引号\"", "第二段"])
        nav = ET.fromstring(z.read("OEBPS/nav.xhtml"))
        labels = [a.text for a in nav.findall(".//x:nav//x:a", NS)]
        self.assertEqual(labels, ["第1章 王朝叛臣", "第2章 重回过去",
                                  "第19章 回门（VIP，未收录）", "第20章 委屈（VIP，未收录）"])
        ncx_labels = [t.text for t in ET.fromstring(z.read("OEBPS/toc.ncx")).findall(".//ncx:navPoint/ncx:navLabel/ncx:text", NS)]
        self.assertEqual(ncx_labels, labels)

    def test_no_cover(self):
        z = self.build(cover=b"<html>not an image</html>")
        self.assertFalse(any(n.startswith("OEBPS/images/") for n in z.namelist()))
        self.assertNotIn("OEBPS/cover.xhtml", z.namelist())


class FetcherCacheTest(unittest.TestCase):
    def test_cache_hit_skips_network_and_bad_pages_not_cached(self):
        class Resp:
            def __init__(self, content):
                self.content = content

            def raise_for_status(self):
                pass

        class Session:
            def __init__(self):
                self.headers = {}
                self.calls = 0
                self.payload = b"<html>blocked</html>"

            def get(self, url, timeout):
                self.calls += 1
                return Resp(self.payload)

        with tempfile.TemporaryDirectory() as d:
            s = Session()
            f = j.Fetcher(Path(d), delay=0, session=s)
            self.assertIn("Mozilla", s.headers["User-Agent"])
            with self.assertRaises(ValueError):
                f.get("u", "c.html", j._validate_chapter)
            self.assertFalse((Path(d) / "c.html").exists())
            s.payload = (FIX / "chapter_8771112_1.html").read_bytes()
            f.get("u", "c.html", j._validate_chapter)
            f.get("u", "c.html", j._validate_chapter)
            self.assertEqual(s.calls, 2)


if __name__ == "__main__":
    unittest.main()
