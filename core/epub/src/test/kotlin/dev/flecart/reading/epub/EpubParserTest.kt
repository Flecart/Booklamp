package dev.flecart.reading.epub

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubParserTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ helpers

    private fun epub(name: String, files: Map<String, Any>, withMimetype: Boolean = true): File {
        val f = tmp.newFile(name)
        ZipOutputStream(f.outputStream()).use { zos ->
            if (withMimetype) {
                val bytes = "application/epub+zip".toByteArray()
                val e = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
                zos.putNextEntry(e); zos.write(bytes); zos.closeEntry()
            }
            for ((path, content) in files) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(if (content is ByteArray) content else content.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return f
    }

    private fun container(opfPath: String) = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="$opfPath" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

    private fun xhtml(body: String, title: String = "", doctype: String = "") = """<?xml version="1.0" encoding="utf-8"?>
$doctype
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="zh-CN">
<head><title>$title</title><style>p { text-indent: 2em; }</style><script>var x = "<p>not text</p>";</script></head>
<body>$body</body></html>"""

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)

    // ------------------------------------------------------------------ EPUB3 with nav

    private fun epub3(): File = epub(
        "epub3.epub",
        mapOf(
            "META-INF/container.xml" to container("OEBPS/content.opf"),
            "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:1234</dc:identifier>
    <dc:title>山竹</dc:title>
    <dc:creator>某作者</dc:creator>
    <dc:language>zh-CN</dc:language>
    <dc:description>&lt;p&gt;一个&lt;b&gt;故事&lt;/b&gt;。&lt;/p&gt;&lt;p&gt;第二段&lt;/p&gt;</dc:description>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="cover-img" href="images/cover.png" media-type="image/png" properties="cover-image"/>
    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
    <item id="c3" href="ch3.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="c2"/>
    <itemref idref="c1"/>
    <itemref idref="c3"/>
  </spine>
</package>""",
            "OEBPS/nav.xhtml" to """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>目录</title></head>
<body>
  <nav epub:type="landmarks"><ol><li><a href="ch1.xhtml">Wrong landmark title</a></li></ol></nav>
  <nav epub:type="toc"><h1>目录</h1><ol>
    <li><a href="ch1.xhtml#start">第一章&nbsp;开始</a></li>
    <li><a href="ch2.xhtml"><span>第二章</span> 相遇</a></li>
  </ol></nav>
</body></html>""",
            "OEBPS/images/cover.png" to png,
            "OEBPS/ch1.xhtml" to xhtml("<h1>第一章 开始</h1><p>　　他走了。</p><p>她来了。</p>"),
            "OEBPS/ch2.xhtml" to xhtml("<p>相遇的时候。</p>"),
            "OEBPS/ch3.xhtml" to xhtml("<h2>第三章 无目录</h2><p>没有目录的章节。</p>", title = "ch3 title"),
        ),
    )

    @Test
    fun epub3WithNav() {
        val book = EpubParser.parse(epub3())
        assertEquals("山竹", book.title)
        assertEquals("某作者", book.author)
        assertEquals("zh-CN", book.language)
        assertEquals("一个故事。\n第二段", book.description)
        assertArrayEquals(png, book.coverImage)

        assertEquals(3, book.chapters.size)
        assertEquals(listOf(0, 1, 2), book.chapters.map { it.index })
        // spine order (c2, c1, c3), not manifest order; titles from the toc nav, not landmarks
        assertEquals("第二章 相遇", book.chapters[0].title)
        assertEquals(listOf("相遇的时候。"), book.chapters[0].paragraphs)
        assertEquals("第一章 开始", book.chapters[1].title)
        // leading heading equal to the title (modulo NBSP vs space) is not repeated as a paragraph
        assertEquals(listOf("他走了。", "她来了。"), book.chapters[1].paragraphs)
        // not in the TOC: falls back to the first heading, which is then not repeated as a paragraph
        assertEquals("第三章 无目录", book.chapters[2].title)
        assertEquals(listOf("没有目录的章节。"), book.chapters[2].paragraphs)
        book.chapters.flatMap { it.paragraphs }.forEach {
            assertTrue("script/style leaked: $it", !it.contains("not text") && !it.contains("text-indent"))
        }
    }

    // ------------------------------------------------------------------ EPUB2 with NCX only

    @Test
    fun epub2WithNcxOnly() {
        val f = epub(
            "epub2.epub",
            mapOf(
                "META-INF/container.xml" to container("content.opf"),
                "content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="BookId">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:title>Old Book</dc:title>
    <dc:creator opf:role="aut">Li Bai</dc:creator>
    <meta name="cover" content="my-cover"/>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="my-cover" href="pics/front.jpg" media-type="image/jpeg"/>
    <item id="a" href="a.html" media-type="application/xhtml+xml"/>
    <item id="b" href="b.html" media-type="application/xhtml+xml"/>
    <item id="c" href="c.html" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx"><itemref idref="a"/><itemref idref="b"/><itemref idref="c"/></spine>
</package>""",
                "toc.ncx" to """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="n1" playOrder="1"><navLabel><text>One</text></navLabel><content src="a.html"/>
      <navPoint id="n1b" playOrder="2"><navLabel><text>One, part two</text></navLabel><content src="a.html#p2"/></navPoint>
    </navPoint>
    <navPoint id="n2" playOrder="3"><navLabel><text>Two &amp; more</text></navLabel><content src="b.html"/></navPoint>
  </navMap>
</ncx>""",
                "pics/front.jpg" to byteArrayOf(9, 8, 7),
                "a.html" to "<html><body><p>Alpha</p><p id=\"p2\">Beta</p></body></html>",
                "b.html" to "<html><body><div>Gamma</div></body></html>",
                "c.html" to "<html><body><p>Delta</p></body></html>",
            ),
        )
        val book = EpubParser.parse(f)
        assertEquals("Old Book", book.title)
        assertEquals("Li Bai", book.author)
        assertNull(book.language)
        assertNull(book.description)
        assertArrayEquals(byteArrayOf(9, 8, 7), book.coverImage)
        assertEquals(listOf("One", "Two & more", "Chapter 3"), book.chapters.map { it.title })
        assertEquals(listOf("Alpha", "Beta"), book.chapters[0].paragraphs)
        assertEquals(listOf("Gamma"), book.chapters[1].paragraphs)
    }

    // ------------------------------------------------------------------ cover page, entities, <br>, nested dirs

    @Test
    fun coverPageEntitiesBrAndNestedDirs() {
        val f = epub(
            "nested.epub",
            mapOf(
                "META-INF/container.xml" to container("OEBPS/content.opf"),
                "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Nested</dc:title></metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="cover" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
    <item id="cimg" href="Images/cover%20art.jpg" media-type="image/jpeg"/>
    <item id="css" href="Styles/style.css" media-type="text/css"/>
    <item id="ch1" href="Text/%E7%AC%AC%E4%B8%80%E7%AB%A0.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="Text/sub/../ch2.xhtml" media-type="application/xhtml+xml"/>
    <item id="img" href="Images/pic.png" media-type="image/png"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="cover" linear="no"/><itemref idref="ch1"/><itemref idref="img"/><itemref idref="ch2"/>
  </spine>
</package>""",
                "OEBPS/toc.ncx" to """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
  <navPoint id="c"><navLabel><text>Cover</text></navLabel><content src="Text/cover.xhtml"/></navPoint>
  <navPoint id="1"><navLabel><text>第一章</text></navLabel><content src="Text/%E7%AC%AC%E4%B8%80%E7%AB%A0.xhtml"/></navPoint>
  <navPoint id="2"><navLabel><text>第二章</text></navLabel><content src="Text/ch2.xhtml#top"/></navPoint>
</navMap></ncx>""",
                "OEBPS/Text/cover.xhtml" to xhtml(
                    "<div class=\"cover\"><img src=\"../Images/cover%20art.jpg\" alt=\"cover\"/></div>\n<p>&nbsp;</p><p>　</p>",
                ),
                "OEBPS/Images/cover art.jpg" to byteArrayOf(1, 1, 2, 3, 5),
                "OEBPS/Text/第一章.xhtml" to xhtml(
                    """<p>&ldquo;你好&rdquo;&hellip;&mdash;&#20320;&#x597D;&amp;&lt;&gt;&copy;&unknownent;</p>
<p>第一行<br/>第二行<br>第三行</p>
<p>　　<span class="a"><b>嵌套<i>标签</i></b>很</span>好。</p>
<p>跨行的
中文句子</p>
<p>English   words
  wrap</p>
<!-- <p>comment</p> -->
<p><ruby>汉<rp>(</rp><rt>hàn</rt><rp>)</rp></ruby>字</p>
<p></p><p>   </p><div><p>内层</p>外层</div>""",
                ),
                "OEBPS/Text/ch2.xhtml" to "<html><body><p>未闭合段落<p>第二段 &amp nbsp less & raw <unknown-tag attr=\"a>b\">尾</body>",
                "OEBPS/Images/pic.png" to png,
                "OEBPS/Styles/style.css" to "p{}",
            ),
        )
        val book = EpubParser.parse(f)
        assertArrayEquals(byteArrayOf(1, 1, 2, 3, 5), book.coverImage)
        // cover page has no text -> skipped; image spine item skipped; indices re-numbered
        assertEquals(listOf("第一章", "第二章"), book.chapters.map { it.title })
        assertEquals(listOf(0, 1), book.chapters.map { it.index })
        assertEquals(
            listOf(
                "“你好”…—你好&<>©&unknownent;",
                "第一行", "第二行", "第三行",
                "嵌套标签很好。",
                "跨行的中文句子",
                "English words wrap",
                "汉字",
                "内层", "外层",
            ),
            book.chapters[0].paragraphs,
        )
        assertEquals(listOf("未闭合段落", "第二段 &amp nbsp less & raw 尾"), book.chapters[1].paragraphs)
    }

    // ------------------------------------------------------------------ remote DTD must not be fetched

    @Test
    fun remoteDoctypeIsNeverFetched() {
        ServerSocket(0).use { server ->
            server.soTimeout = 200
            val hits = AtomicInteger()
            val accepting = Thread {
                while (!server.isClosed) {
                    try {
                        server.accept().use { hits.incrementAndGet() }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                        break
                    }
                }
            }.apply { isDaemon = true; start() }

            val dtd = "http://127.0.0.1:${server.localPort}/xhtml11.dtd"
            val doctype = """<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "$dtd">"""
            val f = epub(
                "dtd.epub",
                mapOf(
                    "META-INF/container.xml" to container("content.opf").replaceFirst(
                        "<container", "<!DOCTYPE container SYSTEM \"$dtd\">\n<container",
                    ),
                    "content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE package SYSTEM "$dtd">
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>DTD &amp; entities&nbsp;test</dc:title></metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx"><itemref idref="c1"/></spine>
</package>""",
                    "toc.ncx" to """<?xml version="1.0"?><!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "$dtd">
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint><navLabel><text>NCX title</text></navLabel><content src="c1.xhtml"/></navPoint></navMap></ncx>""",
                    "nav.xhtml" to xhtml(
                        """<nav epub:type="toc"><ol><li><a href="c1.xhtml">Nav&nbsp;&mdash;&nbsp;title</a></li></ol></nav>""",
                        doctype = doctype,
                    ),
                    "c1.xhtml" to xhtml("<p>Body&nbsp;text&hellip;</p>", doctype = doctype),
                ),
            )
            val book = EpubParser.parse(f)
            assertEquals("DTD & entities test", book.title)
            // nav (DOM-parsed despite the DOCTYPE and undeclared HTML entities) wins over the NCX
            assertEquals("Nav — title", book.chapters.single().title)
            assertEquals(listOf("Body text…"), book.chapters.single().paragraphs)
            Thread.sleep(300)
            assertEquals("parser tried to fetch the external DTD", 0, hits.get())
            server.close()
            accepting.join(1000)
        }
    }

    // ------------------------------------------------------------------ malformed nav falls back to lenient scan

    @Test
    fun malformedNavFallsBackToLenientScan() {
        val f = epub(
            "badnav.epub",
            mapOf(
                "META-INF/container.xml" to container("content.opf"),
                "content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title></metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine><itemref idref="c1"/></spine>
</package>""",
                "nav.xhtml" to "<html><body><nav epub:type=\"toc\"><ol><li><a href='c1.xhtml'>坏的<b>目录</a></li></nav>",
                "c1.xhtml" to "<p>文本</p>",
            ),
        )
        assertEquals("坏的目录", EpubParser.parse(f).chapters.single().title)
    }

    // ------------------------------------------------------------------ errors

    @Test
    fun brokenZipThrowsEpubException() {
        val f = tmp.newFile("broken.epub").apply { writeBytes("PK\u0003\u0004this is not really a zip".toByteArray()) }
        assertThrowsEpub { EpubParser.parse(f) }
        val truncated = tmp.newFile("truncated.epub")
        truncated.writeBytes(epub3().readBytes().copyOf(200))
        assertThrowsEpub { EpubParser.parse(truncated) }
        assertThrowsEpub { EpubParser.parse(File(tmp.root, "does-not-exist.epub")) }
    }

    @Test
    fun missingContainerOrOpfThrowsEpubException() {
        assertThrowsEpub { EpubParser.parse(epub("nocontainer.epub", mapOf("content.opf" to "<package/>"))) }
        assertThrowsEpub {
            EpubParser.parse(epub("noopf.epub", mapOf("META-INF/container.xml" to container("OEBPS/missing.opf"))))
        }
        assertThrowsEpub {
            EpubParser.parse(
                epub("badopf.epub", mapOf("META-INF/container.xml" to container("x.opf"), "x.opf" to "<package><manifest")),
            )
        }
    }

    private fun assertThrowsEpub(block: () -> Unit) {
        try {
            block()
            fail("expected EpubException")
        } catch (_: EpubException) {
        }
    }

    // ------------------------------------------------------------------ unit-level helpers

    @Test
    fun pathResolution() {
        assertEquals("OEBPS/Images/a b.jpg", Paths.resolve("OEBPS/Text/", "../Images/a%20b.jpg"))
        assertEquals("OEBPS/a+b.xhtml", Paths.resolve("OEBPS/", "./a+b.xhtml#frag"))
        assertEquals("x.html", Paths.resolve("", "/x.html"))
        assertEquals("OEBPS/50%.xhtml", Paths.resolve("OEBPS/", "50%.xhtml"))
    }

    // ------------------------------------------------------------------ real-world book (optional)

    @Test
    fun parsesGeneratedShanzhuEpubWhenPresent() {
        val f = File("/home/flecart/reading-app/out/shanzhu.epub")
        org.junit.Assume.assumeTrue("shanzhu.epub not generated yet", f.isFile)
        val book = EpubParser.parse(f)
        assertTrue(book.title.isNotBlank())
        assertTrue(book.chapters.isNotEmpty())
        assertTrue(book.coverImage != null && book.coverImage!!.isNotEmpty())
        // the free chapters keep their nav titles ("第1章 ...")
        assertTrue(book.chapters.any { it.title.startsWith("第1章") })
        assertTrue(book.chapters.count { Regex("^第\\d+章").containsMatchIn(it.title) } >= 10)
        book.chapters.forEachIndexed { i, c ->
            assertEquals(i, c.index)
            assertTrue(c.title.isNotBlank())
            assertTrue(c.paragraphs.isNotEmpty())
            c.paragraphs.forEach { p ->
                assertEquals(p.trim(), p)
                assertTrue(p.isNotEmpty() && !p.startsWith("　") && !p.contains('<'))
            }
        }
    }
}
