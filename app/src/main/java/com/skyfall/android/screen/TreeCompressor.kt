package com.skyfall.android.screen

import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import java.util.Collections
import java.util.IdentityHashMap

class CompressedScreen(
    val text: String,
    val elements: Map<Int, UiNode>,
    val labels: Map<Int, String>,
    val packageName: String?,
    val fullLabels: Map<Int, String>,
    val displayWidth: Int,
    val displayHeight: Int,
    val density: Float = ScreenSnapshot.DEFAULT_DENSITY,
    val listContinues: Boolean = false,
    val captureBlocked: Boolean = false,
) {
    /** Where to touch element [index]: the centre of its visible bounds clipped to the display. */
    fun tapPoint(index: Int): Pair<Int, Int> {
        val node = elements.getValue(index)
        val b = (node.uncovered ?: node.bounds).clippedToDisplay(displayWidth, displayHeight)
        return b.centerX to b.centerY
    }

    fun toScreenObservation(
        screenshotJpegBase64: String? = null,
        captureBlocked: Boolean = this.captureBlocked,
    ): ScreenObservation {
        val summaries = LinkedHashMap<Int, ElementSummary>(elements.size)
        for ((index, node) in elements) {
            val label = labels[index] ?: ""
            val fullLabel = fullLabels[index] ?: label
            val clippedBounds = (node.uncovered ?: node.bounds).clippedToDisplay(displayWidth, displayHeight)
            summaries[index] = ElementSummary(
                index = index,
                label = label,
                fullLabel = fullLabel,
                className = node.className?.substringAfterLast('.')?.ifEmpty { null } ?: "View",
                bounds = clippedBounds,
                clickable = node.clickable,
                editable = node.editable,
                scrollable = node.scrollable,
                password = node.password,
                viewId = node.viewId,
            )
        }
        return ScreenObservation(
            text = text,
            packageName = packageName,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            elementCount = summaries.size,
            elementsByIndex = summaries,
            screenshotJpegBase64 = screenshotJpegBase64,
            captureBlocked = captureBlocked,
        )
    }
}

object TreeCompressor {
    private const val MAX_LABEL = 80
    private const val VOLATILE_LABEL = 16
    private const val PASSWORD_MASK = "[password]"
    const val LIST_CONTINUES = "list continues below (more-below): scroll to see the rest"

    private val DIGIT = Regex("[0-9]")
    private val WHITESPACE = Regex("\\s+")
    private val SURFACE_SUFFIXES = listOf("SurfaceView", "TextureView", "VideoView", "PlayerView")
    private val SEARCH_KEYWORDS = listOf(
        "search in mail",
        "search mail",
        "search settings",
        "search",
        "ask meta ai",
        "find",
        "filter",
        "type a message",
    )
    private val LOADING_WORDS = listOf("loading", "로딩", "불러오는 중")
    private const val MAX_LOADING_LABEL = 20

    private class Entry(val node: UiNode, val fullLabel: String) {
        val label = truncate(fullLabel)
    }

    fun compress(snapshot: ScreenSnapshot, maxElements: Int = 300): CompressedScreen {
        val entries = ArrayList<Entry>()
        val absorbed: MutableSet<UiNode> = Collections.newSetFromMap(IdentityHashMap())
        for (root in snapshot.roots) {
            collect(root, snapshot, entries, absorbed)
        }

        val shown = entries.take(maxElements)
        val elements = LinkedHashMap<Int, UiNode>(shown.size)
        val labels = LinkedHashMap<Int, String>(shown.size)
        val fullLabels = LinkedHashMap<Int, String>(shown.size)
        val sb = StringBuilder()
        sb.append("app: ").append(snapshot.packageName).append(" | screen ")
            .append(snapshot.displayWidth).append('x').append(snapshot.displayHeight)
        if (snapshot.keyboardVisible) sb.append(" | keyboard open")
        val continues = shown.any { it.node.scrollable && it.node.moreAfter && !it.node.horizontal }
        if (continues) sb.append(" | ").append(LIST_CONTINUES)

        shown.forEachIndexed { idx, entry ->
            val index = idx + 1
            elements[index] = entry.node
            labels[index] = entry.label
            fullLabels[index] = entry.fullLabel
            sb.append('\n').append(formatLine(index, entry, snapshot))
        }
        val omitted = entries.size - shown.size
        if (omitted > 0) sb.append("\n... ($omitted more elements omitted)")

        return CompressedScreen(
            text = sb.toString(),
            elements = elements,
            labels = labels,
            packageName = snapshot.packageName,
            fullLabels = fullLabels,
            displayWidth = snapshot.displayWidth,
            displayHeight = snapshot.displayHeight,
            density = snapshot.density,
            listContinues = continues,
        )
    }

    fun compressToObservation(
        snapshot: ScreenSnapshot,
        maxElements: Int = 300,
        screenshotJpegBase64: String? = null,
        captureBlocked: Boolean = false,
    ): ScreenObservation = compress(snapshot, maxElements).toScreenObservation(
        screenshotJpegBase64 = screenshotJpegBase64,
        captureBlocked = captureBlocked,
    )

    private fun formatLine(index: Int, entry: Entry, snapshot: ScreenSnapshot): String {
        val n = entry.node
        val sb = StringBuilder()
        sb.append('[').append(index).append("] ")
            .append(n.className?.substringAfterLast('.')?.ifEmpty { null } ?: "View")
            .append(" \"").append(entry.label).append('"')
        if (n.clickable) sb.append(" clickable")
        if (n.editable) sb.append(" editable")
        if (n.scrollable) {
            sb.append(" scrollable")
            if (n.moreBefore) sb.append(if (n.horizontal) " more-left" else " more-above")
            if (n.moreAfter) sb.append(if (n.horizontal) " more-right" else " more-below")
        }
        if (n.checkable) sb.append(if (n.checked) " checked" else " unchecked")
        if (!n.enabled) sb.append(" disabled")
        if (n.focused) sb.append(" focused")
        if (n.selected) sb.append(" selected")
        if (n.password) sb.append(" password")
        val center = (n.uncovered ?: n.bounds).clippedToDisplay(snapshot.displayWidth, snapshot.displayHeight)
        sb.append(" (").append(center.centerX).append(',').append(center.centerY).append(')')
        return sb.toString()
    }

    private fun ownText(n: UiNode): String? {
        if (n.password) return PASSWORD_MASK
        return n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription?.takeIf { it.isNotBlank() }
    }

    private fun visible(n: UiNode, s: ScreenSnapshot): Boolean {
        if (n.covered) return false
        val b = n.bounds
        if (b.isEmpty) return false
        return b.left < s.displayWidth && b.right > 0 && b.top < s.displayHeight && b.bottom > 0
    }

    private fun collect(
        n: UiNode,
        s: ScreenSnapshot,
        out: MutableList<Entry>,
        absorbed: MutableSet<UiNode>,
    ) {
        if (visible(n, s) && n !in absorbed) {
            val own = ownText(n)
            if (n.isActionable) {
                var label = own ?: if (!n.password) n.hint?.takeIf { it.isNotBlank() } else null
                if (label == null) {
                    val parts = ArrayList<String>()
                    for (c in n.children) gather(c, s, parts, absorbed)
                    label = parts.joinToString(" ")
                }
                out.add(Entry(n, normalize(label)))
            } else if (own != null) {
                out.add(Entry(n, normalize(own)))
            }
        }
        for (c in n.children) collect(c, s, out, absorbed)
    }

    /** Folds non-actionable descendant text into a clickable/actionable parent without crossing actionable children. */
    private fun gather(
        n: UiNode,
        s: ScreenSnapshot,
        parts: MutableList<String>,
        absorbed: MutableSet<UiNode>,
    ) {
        if (n.isActionable) return
        if (visible(n, s)) {
            ownText(n)?.let {
                parts.add(it)
                absorbed.add(n)
            }
        }
        for (c in n.children) gather(c, s, parts, absorbed)
    }

    /**
     * Structural hash of the app windows, ignoring coordinates and volatile digits in short labels.
     */
    fun stabilityHash(snapshot: ScreenSnapshot): Int {
        var h = 17
        h = 31 * h + (snapshot.packageName?.hashCode() ?: 0)
        h = 31 * h + if (snapshot.keyboardVisible) 1 else 0
        for (root in snapshot.appRoots) {
            h = hashNode(root, snapshot, h)
        }
        return h
    }

    private fun hashNode(n: UiNode, s: ScreenSnapshot, seed: Int): Int {
        if (!visible(n, s) && n.children.isEmpty()) return seed
        var h = seed
        if (visible(n, s)) {
            val own = ownText(n) ?: if (!n.password) n.hint else null
            if (own != null || n.isActionable) {
                h = 31 * h + (n.className?.substringAfterLast('.')?.hashCode() ?: 0)
                h = 31 * h + (own?.let { stableLabel(it) }?.hashCode() ?: 0)
                var flags = 0
                if (n.clickable) flags = flags or 1
                if (n.editable) flags = flags or 2
                if (n.scrollable) flags = flags or 4
                if (n.checked) flags = flags or 8
                if (!n.enabled) flags = flags or 16
                if (n.focused) flags = flags or 32
                if (n.selected) flags = flags or 64
                if (n.moreAfter) flags = flags or 128
                if (n.moreBefore) flags = flags or 256
                h = 31 * h + flags
            }
        }
        if (isSurface(n.className)) return h
        for (c in n.children) h = hashNode(c, s, h)
        return h
    }

    /**
     * Finds the best matching element for [query]:
     * exact label match first, then case-insensitive contains match, preferring clickable/editable nodes.
     */
    fun findBestMatch(observation: ScreenObservation, query: String): ElementSummary? {
        val q = query.trim()
        if (q.isEmpty()) return null

        val elements = observation.elementsByIndex.values
        var best: ElementSummary? = null
        var bestScore = Int.MIN_VALUE

        for (el in elements) {
            val candidate = el.fullLabel.ifBlank { el.label }.trim()
            if (candidate.isEmpty()) continue

            val matchTier = when {
                candidate == q -> 400
                candidate.equals(q, ignoreCase = true) -> 300
                candidate.startsWith(q, ignoreCase = true) -> 200
                candidate.contains(q, ignoreCase = true) -> 100
                else -> continue
            }

            val actionableBonus = when {
                el.clickable || el.editable -> 50
                el.scrollable -> 10
                else -> 0
            }
            val lengthPenalty = (candidate.length - q.length).coerceIn(0, 40)
            val score = matchTier + actionableBonus - lengthPenalty
            if (best == null || score > bestScore) {
                best = el
                bestScore = score
            }
        }
        return best
    }

    /**
     * Finds the most likely search bar or search trigger button on screen.
     * Matches "search", "ask meta ai", "find", "filter", "type a message", or an editable node near top of screen.
     */
    fun findSearchBar(observation: ScreenObservation): ElementSummary? {
        val elements = observation.elementsByIndex.values
        if (elements.isEmpty()) return null
        val topCutoffY = if (observation.displayHeight > 0) {
            (observation.displayHeight * 0.35f).toInt()
        } else {
            Int.MAX_VALUE
        }

        var best: ElementSummary? = null
        var bestScore = Int.MIN_VALUE

        for (el in elements) {
            val text = el.fullLabel.ifBlank { el.label }.trim().lowercase()
            val id = el.viewId?.lowercase().orEmpty()
            val kwRank = SEARCH_KEYWORDS.indexOfFirst { kw -> text.contains(kw) }
            val hasKeyword = kwRank >= 0
            val hasSearchViewId = "search" in id
            val nearTop = el.bounds.centerY <= topCutoffY

            if (!hasKeyword && !hasSearchViewId && !(el.editable && nearTop)) continue

            var score = 0
            if (el.editable) score += 200
            else if (el.clickable) score += 100

            if (hasKeyword) {
                // Prioritize search/ask meta ai/find/filter over generic message boxes
                score += 300 - (kwRank * 20)
            }
            if (hasSearchViewId) score += 220
            if (nearTop) score += 40
            // Slight tie-breaker toward upper elements
            score -= (el.bounds.centerY / 100).coerceIn(0, 30)

            if (best == null || score > bestScore) {
                best = el
                bestScore = score
            }
        }
        return best
    }

    fun isSurface(className: String?): Boolean {
        val c = className ?: return false
        val simple = c.substringAfterLast('.')
        return SURFACE_SUFFIXES.any { simple.endsWith(it) } || simple.contains("MapView") || c.contains(".maps.")
    }

    fun isBusy(snapshot: ScreenSnapshot): Boolean {
        if (snapshot.packageName == null) return !snapshot.ownAppInFront
        return snapshot.appRoots.any { nodeBusy(it, snapshot.displayWidth, snapshot.displayHeight) }
    }

    fun isBlank(snapshot: ScreenSnapshot): Boolean =
        !snapshot.activeIsSystem &&
            snapshot.appRoots.none { hasContent(it, snapshot.displayWidth, snapshot.displayHeight) }

    private fun hasContent(node: UiNode, width: Int, height: Int): Boolean {
        if (node.covered) return false
        val b = node.bounds
        val onScreen = b.right > b.left && b.bottom > b.top && b.right > 0 && b.bottom > 0 && b.left < width && b.top < height
        val shown = onScreen &&
            (node.isActionable || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())
        return shown || node.children.any { hasContent(it, width, height) }
    }

    private fun nodeBusy(node: UiNode, width: Int, height: Int): Boolean {
        if (!node.visibleToUser || node.covered) return false
        val b = node.bounds
        val onScreen = b.right > b.left && b.bottom > b.top && b.right > 0 && b.bottom > 0 && b.left < width && b.top < height
        if (onScreen && looksLoading(node)) return true
        return node.children.any { nodeBusy(it, width, height) }
    }

    private fun looksLoading(node: UiNode): Boolean {
        val cls = node.className.orEmpty()
        if (cls.endsWith("ProgressBar") || cls.endsWith("ProgressIndicator")) return !node.hasRange
        if (node.password) return false
        return listOfNotNull(node.text, node.contentDescription).any { raw ->
            val t = raw.trim()
            t.length <= MAX_LOADING_LABEL && LOADING_WORDS.any { t.contains(it, ignoreCase = true) }
        }
    }

    /** Cuts away parts of [bounds] occluded by windows drawn above it. */
    fun visiblePart(bounds: ScreenBounds, above: List<ScreenBounds>): ScreenBounds? {
        var cur = bounds
        for (r in above) {
            if (!r.intersects(cur)) continue
            if (r.contains(cur)) return null
            cur = when {
                r.left <= cur.left && r.right >= cur.right -> when {
                    r.top <= cur.top -> ScreenBounds(cur.left, r.bottom, cur.right, cur.bottom)
                    r.bottom >= cur.bottom -> ScreenBounds(cur.left, cur.top, cur.right, r.top)
                    r.top - cur.top >= cur.bottom - r.bottom -> ScreenBounds(cur.left, cur.top, cur.right, r.top)
                    else -> ScreenBounds(cur.left, r.bottom, cur.right, cur.bottom)
                }
                r.top <= cur.top && r.bottom >= cur.bottom -> when {
                    r.left <= cur.left -> ScreenBounds(r.right, cur.top, cur.right, cur.bottom)
                    r.right >= cur.right -> ScreenBounds(cur.left, cur.top, r.left, cur.bottom)
                    r.left - cur.left >= cur.right - r.right -> ScreenBounds(cur.left, cur.top, r.left, cur.bottom)
                    else -> ScreenBounds(r.right, cur.top, cur.right, cur.bottom)
                }
                r.containsPoint(cur.centerX, cur.centerY) -> return null
                else -> cur
            }
            if (cur.isEmpty) return null
        }
        return cur
    }

    private fun stableLabel(raw: String): String {
        val t = normalize(raw)
        return if (t.length <= VOLATILE_LABEL) DIGIT.replace(t, "0") else t
    }

    private fun normalize(raw: String): String =
        raw.replace(WHITESPACE, " ").trim().replace('"', '\'')

    private fun truncate(t: String): String {
        if (t.length <= MAX_LABEL) return t
        var cut = MAX_LABEL - 3
        if (cut > 0 && t[cut - 1].isHighSurrogate()) cut--
        return t.take(cut) + "..."
    }
}
