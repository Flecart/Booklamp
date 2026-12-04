#!/usr/bin/env python3
"""jjwxc2epub: build an EPUB3 from the *free* chapters of a jjwxc.net novel.

Usage:
    jjwxc2epub.py <novelid|url> [-o out.epub] [--delay 1.5] [--cache DIR]

Policy: VIP (paid) chapters are never fetched. No login, no cookies, no
paywall bypass. They are listed in the table of contents as
"第K章 <title>（VIP，未收录）" and point at a single notice page.

Dependencies: requests, beautifulsoup4. The EPUB is written by hand with zipfile.
"""

from __future__ import annotations

import argparse
import datetime as _dt
import os
import re
import sys
import time
import uuid
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Optional
from xml.sax.saxutils import escape as _xml_escape

from bs4 import BeautifulSoup, Tag

BASE = "https://www.jjwxc.net"
USER_AGENT = (
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"
)
ENCODING = "gb18030"


# --------------------------------------------------------------------------- model


@dataclass
class ChapterRef:
    number: int
    title: str
    vip: bool
    url: Optional[str] = None  # only set for free chapters
    volume: Optional[str] = None


@dataclass
class Novel:
    novel_id: str
    title: str
    author: str
    description: str = ""
    cover_url: Optional[str] = None
    chapters: list[ChapterRef] = field(default_factory=list)


@dataclass
class Chapter:
    ref: ChapterRef
    paragraphs: list[str]


# --------------------------------------------------------------------------- helpers

_ILLEGAL_XML = re.compile("[\x00-\x08\x0b\x0c\x0e-\x1f￾￿]")


def xml_text(s: str) -> str:
    """Escape text for XML content/attributes, dropping XML-illegal characters."""
    return _xml_escape(_ILLEGAL_XML.sub("", s), {'"': "&quot;"})


def decode(data: bytes) -> str:
    return data.decode(ENCODING, errors="replace")


def parse_novel_id(arg: str) -> str:
    arg = arg.strip()
    if arg.isdigit():
        return arg
    m = re.search(r"novelid=(\d+)", arg)
    if not m:
        raise ValueError(f"cannot find a novelid in {arg!r}")
    return m.group(1)


def _clean(s: str) -> str:
    return re.sub(r"\s+", " ", s.replace("　", " ")).strip()


# --------------------------------------------------------------------------- parsing


def parse_index(html: str, novel_id: str) -> Novel:
    """Parse onebook.php?novelid=N: metadata plus the free/VIP chapter list."""
    soup = BeautifulSoup(html, "html.parser")

    title_el = soup.select_one('[itemprop="articleSection"]') or soup.select_one(
        'h1[itemprop="name"]'
    )
    title = _clean(title_el.get_text()) if title_el else ""
    if not title and soup.title:
        m = re.search(r"《(.+?)》", soup.title.get_text())
        title = m.group(1) if m else _clean(soup.title.get_text())

    author_el = soup.select_one('[itemprop="author"]')
    author = _clean(author_el.get_text()) if author_el else ""

    desc_el = soup.find(id="novelintro")
    description = ""
    if desc_el:
        description = "\n".join(
            line for line in (_clean(x) for x in desc_el.get_text("\n").split("\n")) if line
        )

    cover_url = None
    img = soup.select_one("img.noveldefaultimage") or soup.select_one('img[itemprop="image"]')
    if img:
        for attr in ("src", "_src"):
            v = img.get(attr)
            if v and v.startswith(("http", "//")):
                cover_url = "https:" + v if v.startswith("//") else v
                break

    novel = Novel(novel_id, title or f"jjwxc {novel_id}", author or "佚名", description, cover_url)

    free_re = re.compile(r"onebook\.php\?novelid=%s&(?:amp;)?chapterid=(\d+)" % novel_id)
    vip_re = re.compile(r"(?:vip\.php|onebook_vip\.php)\?novelid=%s&(?:amp;)?chapterid=(\d+)" % novel_id)

    volume: Optional[str] = None
    table_rows = soup.find_all("tr")
    for tr in table_rows:
        # Volume heading rows (class "chapterbar"/"volumnfont" on some novels).
        # The last row is itemprop="chapter newestChapter".
        if "chapter" not in (tr.get("itemprop") or "").split():
            vol = tr.select_one(".volumnfont")
            if vol is not None or "chapterbar" in (tr.get("class") or []):
                text = _clean((vol or tr).get_text())
                if text:
                    volume = text
            continue

        tds = tr.find_all("td", recursive=False)
        num_text = _clean(tds[0].get_text()) if tds else ""
        headline = tr.select_one('[itemprop="headline"]') or tr
        left = headline.find("div") or headline
        a = left.find("a")
        if a is None:
            continue
        chap_title = _clean(a.get_text())

        href = a.get("href") or ""
        rel = a.get("rel") or ""
        if isinstance(rel, list):
            rel = " ".join(rel)
        m_free = free_re.search(href)
        m_vip = vip_re.search(href) or vip_re.search(rel)
        if not m_vip and (a.get("id") or "").startswith("vip_"):
            m_vip = re.match(r"vip_(\d+)", a.get("id"))

        if m_free:
            number = int(m_free.group(1))
            url = href if href.startswith("http") else BASE + "/" + href.lstrip("/")
            url = url.replace("http://", "https://", 1)
            novel.chapters.append(ChapterRef(number, chap_title, False, url, volume))
        else:
            # VIP or locked: never fetched.
            if m_vip:
                number = int(m_vip.group(1))
            elif num_text.isdigit():
                number = int(num_text)
            else:
                continue
            novel.chapters.append(ChapterRef(number, chap_title, True, None, volume))
    return novel


def extract_body(html: str) -> list[str]:
    """Return the chapter's paragraphs (author notes, comments and chrome dropped)."""
    soup = BeautifulSoup(html, "html.parser")
    box = soup.find(id="paragraph_comment_content")
    if box is None:
        # Older layout: text lives directly in div.noveltext after the <h2>.
        box = soup.select_one("div.noveltext")
        if box is None:
            raise ValueError("chapter body container not found")
        for sel in ("div", "script", "style", "span", "font", "h2"):
            for el in box.find_all(sel):
                el.decompose()
    else:
        for el in box.find_all(["script", "style", "div"]):
            el.decompose()
    for br in box.find_all("br"):
        br.replace_with("\n")
    text = box.get_text()
    paragraphs = []
    for line in text.split("\n"):
        line = line.replace("　", " ").replace("\xa0", " ").strip()
        if line:
            paragraphs.append(line)
    if not paragraphs:
        raise ValueError("chapter body is empty")
    return paragraphs


# --------------------------------------------------------------------------- fetching


class Fetcher:
    def __init__(self, cache_dir: Path, delay: float = 1.5, session=None):
        import requests  # imported lazily so tests need no network stack

        self.cache_dir = cache_dir
        self.delay = delay
        self.session = session or requests.Session()
        self.session.headers.update(
            {"User-Agent": USER_AGENT, "Accept-Language": "zh-CN,zh;q=0.9"}
        )
        self._last = 0.0

    def get(self, url: str, cache_name: Optional[str] = None,
            validate: Optional[Callable[[bytes], None]] = None) -> bytes:
        path = self.cache_dir / cache_name if cache_name else None
        if path and path.exists():
            return path.read_bytes()
        wait = self.delay - (time.monotonic() - self._last)
        if wait > 0:
            time.sleep(wait)
        resp = self.session.get(url, timeout=30)
        self._last = time.monotonic()
        resp.raise_for_status()
        data = resp.content
        if validate:
            validate(data)  # raises -> not cached
        if path:
            path.parent.mkdir(parents=True, exist_ok=True)
            tmp = path.with_suffix(".tmp")
            tmp.write_bytes(data)
            tmp.replace(path)
        return data


def sniff_image(data: bytes) -> Optional[tuple[str, str]]:
    if data.startswith(b"\xff\xd8\xff"):
        return "image/jpeg", "jpg"
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return "image/png", "png"
    if data[:6] in (b"GIF87a", b"GIF89a"):
        return "image/gif", "gif"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp", "webp"
    return None


# --------------------------------------------------------------------------- EPUB

CONTAINER_XML = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""

CSS = """body { font-family: serif; line-height: 1.8; margin: 0 0.5em; }
h1, h2 { text-align: center; }
p { text-indent: 2em; margin: 0.4em 0; }
p.vip { text-indent: 0; color: #777; }
.cover { text-align: center; }
.cover img { max-width: 100%; max-height: 100%; }
"""


def _xhtml(title: str, body: str, extra_ns: str = "") -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n<!DOCTYPE html>\n'
        f'<html xmlns="http://www.w3.org/1999/xhtml"{extra_ns} xml:lang="zh-CN" lang="zh-CN">\n'
        f"<head>\n<meta charset=\"UTF-8\"/>\n<title>{xml_text(title)}</title>\n"
        '<link rel="stylesheet" type="text/css" href="style.css"/>\n</head>\n'
        f"<body>\n{body}\n</body>\n</html>\n"
    )


def vip_label(ref: ChapterRef) -> str:
    return f"第{ref.number}章 {ref.title}（VIP，未收录）"


def chapter_label(ref: ChapterRef) -> str:
    return f"第{ref.number}章 {ref.title}"


def build_epub(novel: Novel, chapters: dict[int, Chapter], out_path: Path,
               cover: Optional[bytes] = None, identifier: Optional[str] = None,
               modified: Optional[str] = None) -> None:
    """Write an EPUB3 (with NCX for EPUB2 readers) to out_path."""
    identifier = identifier or f"urn:uuid:{uuid.uuid5(uuid.NAMESPACE_URL, f'jjwxc:{novel.novel_id}')}"
    modified = modified or _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    files: list[tuple[str, str, str, Optional[str]]] = []  # (href, media-type, id, properties)
    spine: list[str] = []
    contents: dict[str, bytes] = {}

    cover_info = sniff_image(cover) if cover else None
    if cover_info:
        mt, ext = cover_info
        contents[f"OEBPS/images/cover.{ext}"] = cover
        files.append((f"images/cover.{ext}", mt, "cover-image", "cover-image"))
        contents["OEBPS/cover.xhtml"] = _xhtml(
            novel.title,
            f'<div class="cover"><img src="images/cover.{ext}" alt="{xml_text(novel.title)}"/></div>',
        ).encode("utf-8")
        files.append(("cover.xhtml", "application/xhtml+xml", "cover", None))
        spine.append("cover")

    # Title page with synopsis.
    desc_html = "\n".join(f"<p>{xml_text(p)}</p>" for p in novel.description.split("\n") if p.strip())
    contents["OEBPS/title.xhtml"] = _xhtml(
        novel.title,
        f"<h1>{xml_text(novel.title)}</h1>\n<p class=\"vip\">{xml_text(novel.author)}</p>\n{desc_html}",
    ).encode("utf-8")
    files.append(("title.xhtml", "application/xhtml+xml", "titlepage", None))
    spine.append("titlepage")

    files.append(("nav.xhtml", "application/xhtml+xml", "nav", "nav"))
    files.append(("toc.ncx", "application/x-dtbncx+xml", "ncx", None))
    files.append(("style.css", "text/css", "css", None))
    contents["OEBPS/style.css"] = CSS.encode("utf-8")

    # TOC entries: (label, href, volume)
    toc: list[tuple[str, str, Optional[str]]] = []
    vip_refs = [r for r in novel.chapters if r.vip or r.number not in chapters]
    for ref in novel.chapters:
        ch = chapters.get(ref.number) if not ref.vip else None
        if ch is not None:
            href = f"chapter{ref.number:04d}.xhtml"
            body = f"<h2>{xml_text(ref.title)}</h2>\n" + "\n".join(
                f"<p>{xml_text(p)}</p>" for p in ch.paragraphs
            )
            contents["OEBPS/" + href] = _xhtml(chapter_label(ref), body).encode("utf-8")
            cid = f"c{ref.number:04d}"
            files.append((href, "application/xhtml+xml", cid, None))
            spine.append(cid)
            toc.append((chapter_label(ref), href, ref.volume))
        else:
            toc.append((vip_label(ref), f"vip.xhtml#v{ref.number}", ref.volume))

    if vip_refs:
        items = "\n".join(
            f'<p class="vip" id="v{r.number}">{xml_text(vip_label(r))}</p>' for r in vip_refs
        )
        contents["OEBPS/vip.xhtml"] = _xhtml(
            "VIP 章节（未收录）",
            "<h2>VIP 章节（未收录）</h2>\n"
            "<p>以下章节为晋江 VIP 付费章节，本书未收录。请在晋江文学城购买阅读，支持作者。</p>\n"
            + items,
        ).encode("utf-8")
        files.append(("vip.xhtml", "application/xhtml+xml", "vip", None))
        spine.append("vip")

    # nav.xhtml, grouped by volume when volumes exist.
    def nav_list() -> str:
        out: list[str] = ["<ol>"]
        current_vol: Optional[str] = None
        open_vol = False
        for label, href, vol in toc:
            if vol != current_vol:
                if open_vol:
                    out.append("</ol></li>")
                    open_vol = False
                current_vol = vol
                if vol:
                    out.append(f'<li><a href="{xml_text(href)}">{xml_text(vol)}</a><ol>')
                    open_vol = True
            out.append(f'<li><a href="{xml_text(href)}">{xml_text(label)}</a></li>')
        if open_vol:
            out.append("</ol></li>")
        out.append("</ol>")
        return "\n".join(out)

    nav_body = (
        '<nav epub:type="toc" id="toc">\n<h1>目录</h1>\n' + nav_list() + "\n</nav>"
    )
    contents["OEBPS/nav.xhtml"] = _xhtml(
        "目录", nav_body, ' xmlns:epub="http://www.idpf.org/2007/ops"'
    ).encode("utf-8")

    # toc.ncx (flat).
    points = []
    for i, (label, href, _vol) in enumerate(toc, start=1):
        points.append(
            f'<navPoint id="np{i}" playOrder="{i}"><navLabel><text>{xml_text(label)}</text></navLabel>'
            f'<content src="{xml_text(href)}"/></navPoint>'
        )
    contents["OEBPS/toc.ncx"] = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1" xml:lang="zh-CN">\n'
        f'<head><meta name="dtb:uid" content="{xml_text(identifier)}"/>'
        '<meta name="dtb:depth" content="1"/><meta name="dtb:totalPageCount" content="0"/>'
        '<meta name="dtb:maxPageNumber" content="0"/></head>\n'
        f"<docTitle><text>{xml_text(novel.title)}</text></docTitle>\n"
        f"<docAuthor><text>{xml_text(novel.author)}</text></docAuthor>\n"
        "<navMap>\n" + "\n".join(points) + "\n</navMap>\n</ncx>\n"
    ).encode("utf-8")

    manifest = "\n".join(
        f'    <item id="{i}" href="{xml_text(h)}" media-type="{mt}"'
        + (f' properties="{p}"' if p else "")
        + "/>"
        for h, mt, i, p in files
    )
    spine_xml = "\n".join(f'    <itemref idref="{i}"/>' for i in spine)
    cover_meta = '\n    <meta name="cover" content="cover-image"/>' if cover_info else ""
    opf = f"""<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="zh-CN">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">{xml_text(identifier)}</dc:identifier>
    <dc:title>{xml_text(novel.title)}</dc:title>
    <dc:creator>{xml_text(novel.author)}</dc:creator>
    <dc:language>zh-CN</dc:language>
    <dc:publisher>晋江文学城</dc:publisher>
    <dc:source>{xml_text(f"{BASE}/onebook.php?novelid={novel.novel_id}")}</dc:source>
    <dc:description>{xml_text(novel.description)}</dc:description>
    <meta property="dcterms:modified">{modified}</meta>{cover_meta}
  </metadata>
  <manifest>
{manifest}
  </manifest>
  <spine toc="ncx">
{spine_xml}
  </spine>
</package>
"""
    contents["OEBPS/content.opf"] = opf.encode("utf-8")
    contents["META-INF/container.xml"] = CONTAINER_XML.encode("utf-8")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp = out_path.with_name(out_path.name + ".part")
    with zipfile.ZipFile(tmp, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), b"application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", contents.pop("META-INF/container.xml"), zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/content.opf", contents.pop("OEBPS/content.opf"), zipfile.ZIP_DEFLATED)
        for name in sorted(contents):
            z.writestr(name, contents[name], zipfile.ZIP_DEFLATED)
    os.replace(tmp, out_path)


# --------------------------------------------------------------------------- main


def _validate_chapter(data: bytes) -> None:
    extract_body(decode(data))


def run(novel_arg: str, out: Optional[Path], delay: float, cache: Path) -> int:
    novel_id = parse_novel_id(novel_arg)
    cache_dir = cache / novel_id
    fetcher = Fetcher(cache_dir, delay)

    index_url = f"{BASE}/onebook.php?novelid={novel_id}"
    # The index is always refetched (new chapters may have been released).
    index_html = decode(fetcher.get(index_url))
    (cache_dir).mkdir(parents=True, exist_ok=True)
    novel = parse_index(index_html, novel_id)
    free = [c for c in novel.chapters if not c.vip]
    vip = [c for c in novel.chapters if c.vip]
    print(f"《{novel.title}》 by {novel.author}: {len(free)} free, {len(vip)} VIP chapters", file=sys.stderr)

    chapters: dict[int, Chapter] = {}
    for ref in free:
        try:
            data = fetcher.get(ref.url, f"chapter_{ref.number:04d}.html", _validate_chapter)
            chapters[ref.number] = Chapter(ref, extract_body(decode(data)))
            print(f"  ok  第{ref.number}章 {ref.title} ({len(chapters[ref.number].paragraphs)} paragraphs)",
                  file=sys.stderr)
        except Exception as e:  # keep going; the chapter is listed as not included
            print(f"  ERR 第{ref.number}章 {ref.title}: {e}", file=sys.stderr)

    cover = None
    if novel.cover_url:
        try:
            cover = fetcher.get(novel.cover_url, "cover.bin")
            if not sniff_image(cover):
                cover = None
        except Exception as e:
            print(f"  cover skipped: {e}", file=sys.stderr)

    out = out or Path(f"{novel_id}.epub")
    build_epub(novel, chapters, out, cover)
    print(f"wrote {out}: {len(chapters)} free chapters fetched, {len(vip)} VIP chapters listed "
          f"(not included)", file=sys.stderr)
    return 0 if len(chapters) == len(free) else 2


def main(argv: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(description="Build an EPUB from the free chapters of a jjwxc novel.")
    p.add_argument("novel", help="novel id or onebook.php URL")
    p.add_argument("-o", "--output", type=Path, help="output .epub path (default: <novelid>.epub)")
    p.add_argument("--delay", type=float, default=1.5, help="seconds between requests (default 1.5)")
    default_cache = Path(__file__).resolve().parent.parent / "cache" / "jjwxc"
    p.add_argument("--cache", type=Path, default=default_cache,
                   help=f"raw HTML cache dir (default {default_cache})")
    a = p.parse_args(argv)
    return run(a.novel, a.output, a.delay, a.cache)


if __name__ == "__main__":
    sys.exit(main())
