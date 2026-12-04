package dev.flecart.reading.epub

import dev.flecart.reading.model.ParsedBook
import dev.flecart.reading.model.ParsedChapter
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

private const val NS_DC = "http://purl.org/dc/elements/1.1/"
private const val NS_OPS = "http://www.idpf.org/2007/ops"

private class ManifestItem(val id: String, val path: String, val mediaType: String, val properties: Set<String>)

/** Reads one open EPUB zip. Only APIs available on both the JVM and Android (API 26+) are used. */
internal class EpubReader(private val zip: ZipFile, private val fallbackTitle: String) {

    /** Entries by exact name and lowercase name (for sloppy case in hrefs). */
    private val entries: Map<String, ZipEntry>
    private val entriesLower: Map<String, ZipEntry>

    init {
        val all = zip.entries().asSequence().toList()
        entries = all.associateBy { it.name }
        entriesLower = all.associateBy { it.name.lowercase() }
    }

    fun read(): ParsedBook {
        val containerXml = readText("META-INF/container.xml")
            ?: throw EpubException("Missing META-INF/container.xml")
        val container = Xml.parse(containerXml) ?: throw EpubException("Unparseable META-INF/container.xml")
        val opfPath = Xml.descendants(container.documentElement, "rootfile")
            .map { it.getAttribute("full-path") }
            .firstOrNull { it.isNotBlank() }
            ?.let { Paths.resolve("", it) }
            ?: throw EpubException("container.xml has no rootfile")
        val opfText = readText(opfPath) ?: throw EpubException("Missing OPF package document: $opfPath")
        val opf = Xml.parse(opfText) ?: throw EpubException("Unparseable OPF package document: $opfPath")
        val opfDir = Paths.dir(opfPath)
        val root = opf.documentElement

        // --- manifest
        val manifest = LinkedHashMap<String, ManifestItem>()
        Xml.descendants(root, "manifest").firstOrNull()?.let { m ->
            for (item in Xml.children(m, "item")) {
                val href = item.getAttribute("href")
                if (href.isBlank()) continue
                val id = item.getAttribute("id")
                manifest[id] = ManifestItem(
                    id = id,
                    path = Paths.resolve(opfDir, href),
                    mediaType = item.getAttribute("media-type").trim().lowercase(),
                    properties = item.getAttribute("properties").split(WS).filter { it.isNotEmpty() }.toSet(),
                )
            }
        }
        if (manifest.isEmpty()) throw EpubException("OPF has no manifest items")

        // --- metadata
        val metadata = Xml.descendants(root, "metadata").firstOrNull()
        fun dc(name: String): List<String> = metadata?.let { md ->
            Xml.descendants(md, name)
                .filter { it.namespaceURI == NS_DC || it.namespaceURI == null }
                .map { HtmlText.normalizeParagraph(it.textContent ?: "") }
                .filter { it.isNotEmpty() }
        } ?: emptyList()

        val title = dc("title").firstOrNull()
        val author = dc("creator").firstOrNull()
        val language = dc("language").firstOrNull()
        // Descriptions are often HTML (escaped or not): flatten to plain text.
        val description = metadata?.let { md -> Xml.descendants(md, "description").firstOrNull() }
            ?.let { HtmlText.toPlainText(it.textContent ?: "") }
            ?.ifBlank { null }

        val coverImage = findCover(metadata, manifest)

        // --- spine + toc
        val spine = Xml.descendants(root, "spine").firstOrNull() ?: throw EpubException("OPF has no spine")
        val tocTitles = LinkedHashMap<String, String>()
        // EPUB3 nav first; NCX fills in anything the nav did not name.
        manifest.values.firstOrNull { "nav" in it.properties }?.let { readNav(it.path, tocTitles) }
        val ncxItem = manifest[spine.getAttribute("toc")]
            ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
        ncxItem?.let { readNcx(it.path, tocTitles) }

        val chapters = ArrayList<ParsedChapter>()
        val seen = HashSet<String>()
        for (ref in Xml.children(spine, "itemref")) {
            val item = manifest[ref.getAttribute("idref")] ?: continue
            if (!isHtml(item) || !seen.add(item.path)) continue
            val html = readText(item.path) ?: continue
            val extracted = HtmlText.extract(html)
            if (extracted.paragraphs.isEmpty()) continue // cover / image-only pages
            val chapterTitle = tocTitles[item.path]
                ?: extracted.firstHeading
                ?: extracted.docTitle?.takeIf { it != title }
                ?: "Chapter ${chapters.size + 1}"
            var paragraphs = extracted.paragraphs
            // The body heading usually repeats the chapter title; don't show it twice.
            if (paragraphs.size > 1 && sameText(paragraphs[0], chapterTitle)) paragraphs = paragraphs.drop(1)
            chapters += ParsedChapter(index = chapters.size, title = chapterTitle, paragraphs = paragraphs)
        }
        if (chapters.isEmpty()) throw EpubException("EPUB contains no readable text chapters")

        return ParsedBook(
            title = title ?: fallbackTitle,
            author = author,
            language = language,
            description = description,
            coverImage = coverImage,
            chapters = chapters,
        )
    }

    /** Equality ignoring whitespace differences (NBSP vs space, U+3000, runs). */
    private fun sameText(a: String, b: String): Boolean {
        fun key(s: String) = s.replace('\u00A0', ' ').replace('\u3000', ' ').split(WS).filter { it.isNotEmpty() }.joinToString(" ")
        return key(a) == key(b)
    }

    private fun ext(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    private fun isHtml(item: ManifestItem): Boolean =
        item.mediaType == "application/xhtml+xml" || item.mediaType == "text/html" ||
            ((item.mediaType.isEmpty() || item.mediaType == "application/xml") && ext(item.path) in HTML_EXT)

    private fun isImage(item: ManifestItem) = item.mediaType.startsWith("image/") || ext(item.path) in IMAGE_EXT

    private fun findCover(metadata: Element?, manifest: Map<String, ManifestItem>): ByteArray? {
        val candidates = ArrayList<ManifestItem>()
        // EPUB3: <item properties="cover-image">
        manifest.values.firstOrNull { "cover-image" in it.properties }?.let { candidates += it }
        // EPUB2: <meta name="cover" content="item-id"/> (some tools put an href in content)
        metadata?.let { md ->
            Xml.descendants(md, "meta")
                .firstOrNull { it.getAttribute("name").equals("cover", ignoreCase = true) }
                ?.getAttribute("content")?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { content ->
                    (manifest[content] ?: manifest.values.firstOrNull { it.path.endsWith(Paths.decode(content)) })
                        ?.let { candidates += it }
                }
        }
        // Heuristic: an image whose id or file name contains "cover".
        manifest.values.firstOrNull {
            isImage(it) && (it.id.contains("cover", true) || it.path.substringAfterLast('/').contains("cover", true))
        }?.let { candidates += it }

        for (c in candidates) {
            if (!isImage(c)) continue
            readBytes(c.path)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    private fun readNav(path: String, out: MutableMap<String, String>) {
        val text = readText(path) ?: return
        val dir = Paths.dir(path)
        val doc = Xml.parse(text)
        if (doc != null) {
            val navs = Xml.descendants(doc.documentElement, "nav")
            val toc = navs.firstOrNull { nav ->
                val t = nav.getAttributeNS(NS_OPS, "type").ifEmpty { nav.getAttribute("epub:type") }
                "toc" in t.split(WS)
            } ?: navs.firstOrNull() ?: return
            for (a in Xml.descendants(toc, "a")) addToc(out, dir, a.getAttribute("href"), a.textContent ?: "")
        } else {
            // Lenient fallback for nav documents that are not well-formed XML.
            val start = Regex("<nav\\b[^>]*toc[^>]*>", RegexOption.IGNORE_CASE).find(text)?.range?.first ?: 0
            Regex("<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>([\\s\\S]*?)</a\\s*>", RegexOption.IGNORE_CASE)
                .findAll(text, start)
                .forEach { m ->
                    addToc(out, dir, HtmlText.decodeEntities(m.groupValues[1]), HtmlText.toPlainText(m.groupValues[2]))
                }
        }
    }

    private fun readNcx(path: String, out: MutableMap<String, String>) {
        val text = readText(path) ?: return
        val doc = Xml.parse(text) ?: return
        val dir = Paths.dir(path)
        // navPoints in document order == TOC reading order; the first title per file wins.
        for (np in Xml.descendants(doc.documentElement, "navPoint")) {
            val label = Xml.children(np, "navLabel").firstOrNull()
                ?.let { Xml.children(it, "text").firstOrNull()?.textContent } ?: continue
            val src = Xml.children(np, "content").firstOrNull()?.getAttribute("src") ?: continue
            addToc(out, dir, src, label)
        }
    }

    private fun addToc(out: MutableMap<String, String>, baseDir: String, href: String, label: String) {
        if (href.isBlank() || href.startsWith("#")) return
        if (URI_SCHEME.containsMatchIn(href)) return // external link
        val title = HtmlText.normalizeParagraph(label)
        if (title.isEmpty()) return
        val path = Paths.resolve(baseDir, href)
        if (path !in out) out[path] = title
    }

    // ---------------------------------------------------------------- zip access

    private fun entry(path: String): ZipEntry? = entries[path] ?: entriesLower[path.lowercase()]

    private fun readBytes(path: String): ByteArray? {
        val e = entry(path) ?: return null
        if (e.isDirectory) return null
        return zip.getInputStream(e).use { it.readBytes() }
    }

    private fun readText(path: String): String? = readBytes(path)?.let { TextDecoder.decode(it) }

    private companion object {
        val WS = Regex("\\s+")
        val URI_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
        val HTML_EXT = setOf("xhtml", "html", "htm", "xml")
        val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    }
}

/** Bytes -> String honoring BOMs, the XML declaration and <meta charset>; defaults to UTF-8. */
internal object TextDecoder {
    private val XML_ENC = Regex("<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9._:-]+)[\"']", RegexOption.IGNORE_CASE)
    private val META_CHARSET = Regex("<meta[^>]*charset\\s*=\\s*[\"']?([A-Za-z0-9._:-]+)", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray): String {
        fun startsWith(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        if (startsWith(0xEF, 0xBB, 0xBF)) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        if (startsWith(0xFE, 0xFF)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        if (startsWith(0xFF, 0xFE)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val declared = XML_ENC.find(head)?.groupValues?.get(1) ?: META_CHARSET.find(head)?.groupValues?.get(1)
        val charset = declared?.let {
            try {
                // GB2312/GBK are subsets of GB18030; real-world "gb2312" files often use GBK-only characters.
                Charset.forName(if (it.equals("gb2312", true) || it.equals("gbk", true)) "GB18030" else it)
            } catch (_: Exception) {
                null
            }
        } ?: Charsets.UTF_8
        return String(bytes, charset)
    }
}

/** Zip-internal path helpers. Results never start with '/'. */
internal object Paths {
    fun dir(path: String): String = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /** Percent-decodes (UTF-8). '+' stays literal; malformed escapes are kept as-is. */
    fun decode(href: String): String {
        if (href.indexOf('%') < 0) return href
        val bytes = href.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            if (b == '%'.code.toByte() && i + 2 < bytes.size) {
                val hi = Character.digit(bytes[i + 1].toInt().toChar(), 16)
                val lo = Character.digit(bytes[i + 2].toInt().toChar(), 16)
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo); i += 3; continue
                }
            }
            out.write(b.toInt()); i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Collapses '.', '..', backslashes and duplicate slashes. */
    fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (seg in path.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts += seg
            }
        }
        return parts.joinToString("/")
    }

    /** Resolves [href] (relative, possibly URL-encoded, maybe with #fragment) against [baseDir]. */
    fun resolve(baseDir: String, href: String): String {
        val decoded = decode(href.trim().substringBefore('#'))
        return if (decoded.startsWith("/")) normalize(decoded) else normalize(baseDir + decoded)
    }
}

/** Hardened, namespace-aware DOM parsing that never resolves external DTDs or entities. */
internal object Xml {
    private val factory: DocumentBuilderFactory by lazy {
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            trySet { isExpandEntityReferences = false }
            trySet { isXIncludeAware = false }
            trySet { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            trySet { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            trySet { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            trySet { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            trySet { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
            trySet { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        }
    }

    private inline fun trySet(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Unsupported on this platform (e.g. Android's parser). Harmless: the DOCTYPE is stripped
            // before parsing and the entity resolver below returns empty input.
        }
    }

    private fun builder(): DocumentBuilder = synchronized(this) { factory.newDocumentBuilder() }.apply {
        setEntityResolver { _, _ -> InputSource(StringReader("")) }
        setErrorHandler(SilentErrors)
    }

    /** Report nothing to stderr; fatal errors still abort the parse. */
    private object SilentErrors : ErrorHandler {
        override fun warning(e: SAXParseException) {}
        override fun error(e: SAXParseException) {}
        override fun fatalError(e: SAXParseException): Unit = throw e
    }

    /** Parses already-decoded XML text; null if it is not well-formed even after sanitizing. */
    fun parse(text: String): Document? = try {
        builder().parse(InputSource(StringReader(stripXmlDecl(HtmlText.sanitizeXml(text)))))
    } catch (_: Exception) {
        null
    }

    /** The text is already decoded, so drop the declaration (its encoding would no longer match). */
    private fun stripXmlDecl(s: String): String {
        val t = s.trimStart()
        if (!t.startsWith("<?xml")) return t
        val end = t.indexOf("?>")
        return if (end < 0) t else t.substring(end + 2)
    }

    private fun Node.localNameOrName(): String = localName ?: nodeName.substringAfter(':')

    fun children(parent: Element, localName: String): List<Element> {
        val out = ArrayList<Element>()
        val nl = parent.childNodes
        for (i in 0 until nl.length) {
            val n = nl.item(i)
            if (n is Element && n.localNameOrName() == localName) out += n
        }
        return out
    }

    /** All descendant elements with the given local name, in document order. */
    fun descendants(parent: Element, localName: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(e: Element) {
            val nl = e.childNodes
            for (i in 0 until nl.length) {
                val n = nl.item(i)
                if (n is Element) {
                    if (n.localNameOrName() == localName) out += n
                    walk(n)
                }
            }
        }
        walk(parent)
        return out
    }
}
