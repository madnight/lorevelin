package org.beuke.localreader

import java.net.URI
import java.io.IOException
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.Jsoup

private const val MAX_TOC_TITLE = 512

private data class EpubLink(val href: String, val title: String)

/** Read EPUB 3 navigation and EPUB 2 NCX entries; prefer EPUB 3 labels when both exist. */
internal fun epubToc(opf: Element, base: URI, read: (String) -> String): Map<String, Map<String, String>> {
    val items = opf.select("manifest > item")
    val nav = items.firstOrNull { "nav" in it.attr("properties").split(Regex("\\s+")) }
    val ncxId = opf.selectFirst("spine")?.attr("toc")
    val ncx = items.firstOrNull {
        it.attr("id") == ncxId || it.attr("media-type") == "application/x-dtbncx+xml"
    }
    val result = linkedMapOf<String, MutableMap<String, String>>()
    for ((item, parser) in listOf(nav to ::navLinks, ncx to ::ncxLinks)) {
        val origin = item?.let { localEpubUri(base, it.attr("href")) } ?: continue
        val links = optionalToc(origin.path.removePrefix("/"), read, parser)
        for (link in links) {
            val uri = localEpubUri(origin, link.href) ?: continue
            if (link.title.isNotBlank()) result.getOrPut(uri.path.removePrefix("/")) { linkedMapOf() }
                .putIfAbsent(uri.fragment.orEmpty(), link.title.take(MAX_TOC_TITLE))
        }
    }
    return result
}

/** Missing or malformed optional navigation is not a failure of the readable spine. */
private fun optionalToc(path: String, read: (String) -> String, parse: (String) -> List<EpubLink>): List<EpubLink> =
    try {
        parse(read(path))
    } catch (_: IOException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

private fun navLinks(content: String): List<EpubLink> {
    val toc = Jsoup.parse(content).select("nav").firstOrNull {
        "toc" in it.attr("epub:type").split(Regex("\\s+")) || it.attr("role") == "doc-toc"
    }
    return toc?.select("a[href]")?.map { EpubLink(it.attr("href"), it.text()) }.orEmpty()
}

private fun ncxLinks(content: String): List<EpubLink> =
    Jsoup.parse(content, "", Parser.xmlParser()).select("navPoint").mapNotNull { point ->
        val title = point.children().firstOrNull { it.normalName().equals("navlabel", true) }
            ?.text().orEmpty()
        val href = point.children().firstOrNull { it.normalName().equals("content", true) }
            ?.attr("src").orEmpty()
        href.takeIf(String::isNotBlank)?.let { EpubLink(it, title) }
    }

/** Resolve only local EPUB paths; never fetch URLs found inside an ebook. */
internal fun localEpubUri(base: URI, href: String): URI? {
    if (href.isBlank()) return null
    return runCatching { base.resolve(href) }.getOrNull()?.takeIf {
        it.scheme == "https" && it.host == "epub.invalid" && it.path != null &&
            it.path.split('/').none { part -> part == ".." }
    }
}

private fun blockElements(body: Element): Set<Element> =
    body.select("h1,h2,h3,h4,h5,h6,p,li,blockquote").filter { e ->
        generateSequence(e.parent()) { it.parent() }.none { it.tagName() in setOf("p", "li", "blockquote") }
    }.toSet()

private fun anchorLabel(element: Element, labels: Map<String, String>): String? =
    element.id().takeIf(String::isNotBlank)?.let(labels::get)
        ?: element.attr("name").takeIf(String::isNotBlank)?.let(labels::get)

private fun sectionLabel(element: Element, isBlock: Boolean, labels: Map<String, String>): String? =
    anchorLabel(element, labels) ?: if (isBlock) element.getAllElements()
        .firstNotNullOfOrNull { anchorLabel(it, labels) } else null

/** Yield prose in DOM order, creating a new section at each actual TOC anchor. */
internal fun epubSections(body: Element, labels: Map<String, String>, fallback: String): List<Pair<String, String>> {
    val blocks = blockElements(body)
    if (blocks.isEmpty()) return listOf((labels[""] ?: fallback) to body.text())
    val result = mutableListOf<Pair<String, String>>()
    var title = labels[""] ?: fallback
    val current = StringBuilder()
    fun flush() {
        if (current.isNotBlank()) result.add(title to current.toString())
        current.clear()
    }
    for (element in body.getAllElements()) {
        val enclosingBlock = generateSequence(element.parent()) { it.parent() }.firstOrNull { it in blocks }
        if (enclosingBlock != null) continue
        val label = sectionLabel(element, element in blocks, labels)
        if (label != null) {
            flush()
            title = label
        }
        if (element in blocks) {
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(element.text())
        }
    }
    flush()
    return result
}
