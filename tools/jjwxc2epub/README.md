# jjwxc2epub

Desktop tool that turns the **free** chapters of a [晋江文学城 (jjwxc.net)](https://www.jjwxc.net)
novel into an EPUB3 file you can import into 书灯 Shudeng. The Android app never fetches websites;
this script is the only scraper.

> **Responsible use.** For personal reading only. The script downloads only the chapters that
> jjwxc shows for free to everyone, slowly and with a cache. Do not share or publish the EPUBs
> you make: the novels belong to their authors. Respect the site's terms, and buy the VIP
> chapters to support the author.

## Usage

```sh
tools/.venv/bin/python tools/jjwxc2epub/jjwxc2epub.py <novelid|url> [-o out.epub] [--delay 1.5] [--cache DIR]

# example
tools/.venv/bin/python tools/jjwxc2epub/jjwxc2epub.py 8771112 -o out/book.epub
```

- `novelid|url`: a numeric novel id or any `onebook.php?novelid=N...` URL.
- `-o`: output path (default `<novelid>.epub`).
- `--delay`: seconds between HTTP requests (default 1.5). Please stay polite.
- `--cache`: where raw chapter HTML is stored (default `tools/cache/jjwxc/`, gitignored).
  A re-run skips chapters that are already cached. The chapter list is always refetched.
  Pages that have no chapter text, such as error or block pages, are never cached.

Dependencies: `requests` and `beautifulsoup4`. They are already in `tools/.venv`.
Pages are GB18030 and are decoded explicitly.

Exit status: 0 if every free chapter was included, 2 if some failed (they are reported on stderr
and the EPUB is still written).

## VIP policy

VIP (paid) chapters are **never fetched**. The script uses no login, no cookies and no paywall
bypass. VIP chapters appear in the table of contents as `第K章 <title>（VIP，未收录）` and link to one
notice page (`vip.xhtml#vK`) that lists them. They have no content file of their own. The notice page
exists because EPUB nav and NCX entries need a link target. To read them,
buy them on jjwxc and support the author.

## What gets extracted

- Metadata comes from `onebook.php?novelid=N`: title, author, synopsis (`#novelintro`), cover and
  the chapter list (`tr[itemprop~=chapter]`). Free rows link `onebook.php?novelid=N&chapterid=K`.
  VIP rows carry `rel=".../onebook_vip.php?..."` and `id="vip_K"`. Volume heading rows
  (`.volumnfont` / `tr.chapterbar`) become nav groups. This is best effort and untested, because the
  sample novel has no volumes.
- The chapter body is the text of `#paragraph_comment_content`. Author notes (`作者有话说`), comments,
  bookmarks and the rest of the site chrome sit outside it and are dropped. The leading U+3000
  indentation is stripped, and every line break starts a new `<p>`.

## Output layout

`mimetype` is the first entry and is stored uncompressed. The other entries are
`META-INF/container.xml`, `OEBPS/content.opf` (dc:title, dc:creator, dc:language zh-CN,
dc:identifier as a stable UUID per novel, dc:description), `nav.xhtml`, `toc.ncx`, `cover.xhtml` with
`images/cover.*` when a cover exists, `title.xhtml` (synopsis), `chapterNNNN.xhtml` (one per free
chapter, `lang="zh-CN"`, `<h2>` title and one `<p>` per paragraph), and `vip.xhtml`.

Validated with [EPUBCheck](https://github.com/w3c/epubcheck):
`java -jar tools/bin/epubcheck-dl/epubcheck-5.4.0/epubcheck.jar out/book.epub` reported 0 errors and 0 warnings.

## Tests

```sh
tools/.venv/bin/python -m unittest discover -s tools/jjwxc2epub
```

The tests use no network. They run against small GB18030 fixtures in `fixtures/` that copy the
site's page structure but contain only made-up text (no real novel content). They cover
free and VIP chapter-list parsing, body extraction, the EPUB structure and cache behaviour.
