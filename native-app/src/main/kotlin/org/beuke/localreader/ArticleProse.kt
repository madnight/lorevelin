package org.beuke.localreader

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor

/** Select the prose-rich section of an ordinary web page without fetching linked content. */
internal object ArticleProse {
    private val containers = setOf("article", "main", "section", "div", "body")
    private val proseTags = setOf("p", "blockquote", "dd", "li")
    private const val MIN_PROSE_LENGTH = 30
    private const val MIN_LETTERS = 20
    private const val MAX_PROSE_LINK_DENSITY = 0.5
    private const val MAX_LINK_DENSITY = 0.65
    private const val MIN_NON_LINKED_CHARACTERS = 40
    private const val STRONG_LINK_DENSITY = 0.85
    private const val BASE_COVERAGE_WEIGHT = 0.6
    private const val PROSE_COVERAGE_WEIGHT = 0.4
    private const val ARTICLE_BONUS = 1.15
    private const val MAIN_BONUS = 1.1

    /** A single bottom-up pass scores text density without rescanning nested page wrappers. */
    fun select(body: Element): Element {
        val stack = ArrayDeque<Metrics>()
        var candidate = body
        var bestScore = 0.0
        body.traverse(
            object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    stack.addLast(Metrics())
                }

                override fun tail(node: Node, depth: Int) {
                    val metrics = stack.removeLast()
                    if (node is TextNode) metrics.count(node.wholeText)
                    if (node is Element) {
                        metrics.finish(node.tagName())
                        val score = score(node, metrics)
                        if (score > bestScore) {
                            bestScore = score
                            candidate = node
                        }
                    }
                    stack.lastOrNull()?.include(metrics)
                }
            }
        )
        return candidate
    }

    /** Penalize candidate containers with mostly links or non-prose text; favor semantic articles. */
    private fun score(element: Element, metrics: Metrics): Double {
        val roleMain = element.attr("role") == "main"
        val tag = element.tagName()
        val isContainer = tag in containers || roleMain
        if (!isContainer || metrics.prose == 0L || metrics.characters == 0L) return 0.0
        val coverage = metrics.prose.toDouble() / metrics.characters
        val nonLinkDensity = 1.0 - metrics.linkDensity
        val semantic = when {
            tag == "article" -> ARTICLE_BONUS
            tag == "main" || roleMain -> MAIN_BONUS
            else -> 1.0
        }
        return metrics.prose * (BASE_COVERAGE_WEIGHT + PROSE_COVERAGE_WEIGHT * coverage) *
            nonLinkDensity * nonLinkDensity * semantic
    }

    /** Drop navigation-like blocks while retaining genuine prose that contains an inline citation. */
    fun isLinkDense(element: Element, textLength: Int): Boolean {
        if (textLength <= 0 || element.tagName().startsWith("h")) return false
        val linked = element.select("a").sumOf { it.text().length }.coerceAtMost(textLength)
        val linkDensity = linked.toDouble() / textLength
        return linkDensity >= STRONG_LINK_DENSITY ||
            (linkDensity >= MAX_LINK_DENSITY && textLength - linked < MIN_NON_LINKED_CHARACTERS)
    }

    /** Temporary per-node statistics; only the current DFS ancestry is retained. */
    private class Metrics {
        var characters = 0L
            private set
        private var letters = 0L
        private var linked = 0L
        var prose = 0L
            private set

        val linkDensity: Double
            get() = if (characters == 0L) 0.0 else linked.toDouble() / characters

        fun count(text: String) {
            val trimmed = text.trim()
            characters = trimmed.length.toLong()
            letters = trimmed.count(Char::isLetter).toLong()
        }

        fun include(child: Metrics) {
            characters += child.characters
            letters += child.letters
            linked += child.linked
            prose += child.prose
        }

        fun finish(tag: String) {
            if (tag == "a") {
                linked = characters
                prose = 0
            } else if (tag in proseTags && hasUncountedProse()) {
                // A blockquote/list containing already-counted paragraphs must not double count.
                prose = characters - linked
            }
        }

        private fun hasUncountedProse() = prose == 0L && characters - linked >= MIN_PROSE_LENGTH &&
            letters >= MIN_LETTERS && linkDensity < MAX_PROSE_LINK_DENSITY
    }
}
