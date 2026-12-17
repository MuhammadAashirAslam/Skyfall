package com.skyfall.android.brain

sealed class SkyfallCommand {
    data class TapIndex(val index: Int) : SkyfallCommand()
    data class TapCoord(val x: Int, val y: Int) : SkyfallCommand()
    data class TypeText(val index: Int?, val text: String) : SkyfallCommand()
    data object PressEnter : SkyfallCommand()
    data class Scroll(val direction: String) : SkyfallCommand()
    data class GlobalNav(val action: String) : SkyfallCommand()
    data class OpenApp(val name: String) : SkyfallCommand()
    data class OpenUrl(val url: String) : SkyfallCommand()
    data class ComposeEmail(val to: String, val subject: String, val body: String) : SkyfallCommand()
    data class SearchInApp(val query: String) : SkyfallCommand()
    data class GuideHighlight(val index: Int?, val x: Int?, val y: Int?, val label: String) : SkyfallCommand()
    data class Heard(val text: String) : SkyfallCommand()
    data class Say(val text: String) : SkyfallCommand()
    data class WaitMs(val ms: Long) : SkyfallCommand()
    data class Done(val summary: String) : SkyfallCommand()
}

object LineParser {

    private val LINE_PREFIX = Regex("""^\s*(?:[-*•>]+\s*|\d+[.)]\s+|`+\s*)*""")
    private val FUNC_CALL = Regex("""^([A-Za-z_]+)\((.*)\)\s*;?$""")
    private val VERB_SPLIT = Regex("""^([A-Za-z_]+)\b(.*)$""")
    private val INDEX_TAIL = Regex("""^#(\d{1,6})\b(.*)$""")
    private val TWO_NUMS = Regex("""^(-?\d+(?:\.\d+)?)[\s,]+(-?\d+(?:\.\d+)?)(.*)$""")
    private val ONE_NUM = Regex("""^(-?\d+(?:\.\d+)?)(?:\s.*)?$""")

    private val VALID_SCROLL_DIRS = setOf("down", "up", "left", "right")
    private val VALID_GLOBAL_ACTIONS = setOf("back", "home", "recents", "notifications")

    private const val MAX_WAIT_MS = 10_000L
    private const val MAX_TYPE_CHARS = 2_000
    private const val MAX_GRID = 1000

    fun parseAll(text: String): List<SkyfallCommand> {
        return text.lineSequence().mapNotNull(::parseLine).toList()
    }

    fun parseLine(raw: String): SkyfallCommand? {
        val cleaned = cleanLine(raw)
        if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//") || cleaned.startsWith("```")) {
            return null
        }

        val verbMatch = VERB_SPLIT.matchEntire(cleaned) ?: return null
        val verbWord = verbMatch.groupValues[1]
        val rawVerb = verbWord.lowercase()
        val verb = when (rawVerb) {
            "click", "press" -> if (verbMatch.groupValues[2].trim().startsWith("#")) "tap" else rawVerb
            "write" -> "type"
            "sleep" -> "wait"
            "finish" -> "done"
            "point" -> "guide"
            else -> rawVerb
        }
        val rest = verbMatch.groupValues[2].trim()

        return when (verb) {
            "tap", "click" -> parseTap(rest)
            "type" -> parseType(rest, capitalizedVerb = verbWord.first().isUpperCase())
            "enter" -> if (rest.isEmpty()) SkyfallCommand.PressEnter else null
            "press" -> parsePress(rest)
            "scroll" -> parseScroll(rest)
            "back", "home", "recents", "notifications" -> {
                if (rest.isEmpty() || verbWord.first().isLowerCase() && rest.equals("screen", ignoreCase = true)) {
                    SkyfallCommand.GlobalNav(verb)
                } else {
                    null
                }
            }
            "open_app" -> extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase())
                ?.takeIf { it.isNotBlank() }
                ?.let { SkyfallCommand.OpenApp(it) }
            "open_url" -> extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase())
                ?.takeIf { it.isNotBlank() }
                ?.let { SkyfallCommand.OpenUrl(normalizeUrl(it)) }
            "open" -> parseOpen(rest, capitalizedVerb = verbWord.first().isUpperCase())
            "compose_email" -> parseComposeEmail(rest)
            "search_in_app" -> extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase())
                ?.takeIf { it.isNotBlank() }
                ?.let { SkyfallCommand.SearchInApp(it) }
            "guide" -> parseGuide(rest)
            "heard" -> extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase())
                ?.takeIf { it.isNotBlank() }
                ?.let { SkyfallCommand.Heard(it) }
            "say" -> extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase())
                ?.takeIf { it.isNotBlank() }
                ?.let { SkyfallCommand.Say(it) }
            "wait" -> parseWait(rest)
            "done" -> {
                val summary = if (rest.isEmpty()) "" else extractSingleArg(rest, capitalizedVerb = verbWord.first().isUpperCase()) ?: return null
                SkyfallCommand.Done(summary)
            }
            else -> null
        }
    }

    private fun cleanLine(raw: String): String {
        val smartNormalized = buildString(raw.length) {
            for (ch in raw) {
                append(
                    when (ch) {
                        '\u201C', '\u201D', '\u201E' -> '"'
                        '\u2018', '\u2019' -> '\''
                        else -> ch
                    }
                )
            }
        }.trim()
        val withoutPrefix = LINE_PREFIX.replaceFirst(smartNormalized, "").trimEnd('`').trim()
        val funcMatch = FUNC_CALL.matchEntire(withoutPrefix)
        return if (funcMatch != null) {
            "${funcMatch.groupValues[1]} ${funcMatch.groupValues[2]}".trim()
        } else {
            withoutPrefix
        }
    }

    private fun parseTap(rest: String): SkyfallCommand? {
        if (rest.isEmpty()) return null
        val indexMatch = INDEX_TAIL.matchEntire(rest)
        if (indexMatch != null) {
            val idx = indexMatch.groupValues[1].toIntOrNull() ?: return null
            if (idx < 0 || indexMatch.groupValues[2].trim().isNotEmpty()) return null
            return SkyfallCommand.TapIndex(idx)
        }
        val coordMatch = TWO_NUMS.matchEntire(rest) ?: return null
        val x = coordMatch.groupValues[1].toDoubleOrNull()?.let { Math.round(it).toInt() } ?: return null
        val y = coordMatch.groupValues[2].toDoubleOrNull()?.let { Math.round(it).toInt() } ?: return null
        if (x !in 0..MAX_GRID || y !in 0..MAX_GRID) return null
        return SkyfallCommand.TapCoord(x, y)
    }

    private fun parseType(rest: String, capitalizedVerb: Boolean): SkyfallCommand? {
        if (rest.isEmpty()) return null
        val indexMatch = INDEX_TAIL.matchEntire(rest)
        if (indexMatch != null) {
            val idx = indexMatch.groupValues[1].toIntOrNull() ?: return null
            val tail = indexMatch.groupValues[2].trim().removePrefix(":").trim()
            val text = parseQuotedString(tail)?.value ?: return null
            if (text.isEmpty() || text.length > MAX_TYPE_CHARS) return null
            return SkyfallCommand.TypeText(idx, text)
        }
        val text = extractSingleArg(rest, capitalizedVerb) ?: return null
        if (text.isEmpty() || text.length > MAX_TYPE_CHARS) return null
        return SkyfallCommand.TypeText(null, text)
    }

    private fun parsePress(rest: String): SkyfallCommand? {
        val norm = rest.lowercase().trim()
        return when (norm) {
            "enter", "return" -> SkyfallCommand.PressEnter
            in VALID_GLOBAL_ACTIONS -> SkyfallCommand.GlobalNav(norm)
            else -> null
        }
    }

    private fun parseScroll(rest: String): SkyfallCommand? {
        val dir = rest.lowercase().trim().split(Regex("\\s+")).firstOrNull() ?: return null
        return if (dir in VALID_SCROLL_DIRS) SkyfallCommand.Scroll(dir) else null
    }

    private fun parseOpen(rest: String, capitalizedVerb: Boolean): SkyfallCommand? {
        val target = extractSingleArg(rest, capitalizedVerb)?.trim() ?: return null
        if (target.isEmpty()) return null
        return if (looksLikeUrl(target)) {
            SkyfallCommand.OpenUrl(normalizeUrl(target))
        } else {
            SkyfallCommand.OpenApp(target)
        }
    }

    private fun parseComposeEmail(rest: String): SkyfallCommand? {
        val args = parseQuotedArgs(rest)
        if (args.size != 3) return null
        val (to, subject, body) = args
        if (to.isBlank()) return null
        return SkyfallCommand.ComposeEmail(to.trim(), subject, body)
    }

    private fun parseGuide(rest: String): SkyfallCommand? {
        if (rest.isEmpty()) return null
        val indexMatch = INDEX_TAIL.matchEntire(rest)
        if (indexMatch != null) {
            val idx = indexMatch.groupValues[1].toIntOrNull() ?: return null
            val tail = indexMatch.groupValues[2].trim().removePrefix(":").trim()
            val label = if (tail.isEmpty()) "" else (parseQuotedString(tail)?.value ?: unquoteBare(tail))
            return SkyfallCommand.GuideHighlight(index = idx, x = null, y = null, label = label)
        }
        val coordMatch = TWO_NUMS.matchEntire(rest) ?: return null
        val x = coordMatch.groupValues[1].toDoubleOrNull()?.let { Math.round(it).toInt() } ?: return null
        val y = coordMatch.groupValues[2].toDoubleOrNull()?.let { Math.round(it).toInt() } ?: return null
        if (x !in 0..MAX_GRID || y !in 0..MAX_GRID) return null
        val tail = coordMatch.groupValues[3].trim().removePrefix(":").trim()
        val label = if (tail.isEmpty()) "" else (parseQuotedString(tail)?.value ?: unquoteBare(tail))
        return SkyfallCommand.GuideHighlight(index = null, x = x, y = y, label = label)
    }

    private fun parseWait(rest: String): SkyfallCommand? {
        val numMatch = ONE_NUM.matchEntire(rest) ?: return null
        val ms = numMatch.groupValues[1].toDoubleOrNull()?.let { Math.round(it) } ?: return null
        if (ms !in 0L..MAX_WAIT_MS) return null
        return SkyfallCommand.WaitMs(ms)
    }

    private fun extractSingleArg(rest: String, capitalizedVerb: Boolean): String? {
        val trimmed = rest.trim().removePrefix(":").trim()
        if (trimmed.isEmpty()) return null
        val quoted = parseQuotedString(trimmed)
        if (quoted != null && quoted.nextIndex == trimmed.length) {
            return quoted.value
        }
        // Unquoted capitalized verb lines like "Type your search query" are prose, not commands.
        if (capitalizedVerb) return null
        if (trimmed.first() == '"' || trimmed.first() == '\'') return null
        return trimmed
    }

    private fun unquoteBare(text: String): String = text.trim().trim('"', '\'')

    private data class QuotedParse(val value: String, val nextIndex: Int)

    private fun parseQuotedString(input: String, startIndex: Int = 0): QuotedParse? {
        var i = startIndex
        while (i < input.length && input[i].isWhitespace()) i++
        if (i >= input.length) return null
        val quote = input[i]
        if (quote != '"' && quote != '\'') return null
        i++
        val sb = StringBuilder()
        while (i < input.length) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < input.length) {
                val next = input[i + 1]
                when (next) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '"' -> sb.append('"')
                    '\'' -> sb.append('\'')
                    '\\' -> sb.append('\\')
                    else -> sb.append(next)
                }
                i += 2
                continue
            }
            if (ch == quote) {
                return QuotedParse(sb.toString(), i + 1)
            }
            sb.append(ch)
            i++
        }
        return null
    }

    private fun parseQuotedArgs(input: String): List<String> {
        val result = mutableListOf<String>()
        var idx = 0
        while (idx < input.length) {
            while (idx < input.length && (input[idx].isWhitespace() || input[idx] == ',')) idx++
            if (idx >= input.length) break
            val parsed = parseQuotedString(input, idx) ?: return emptyList()
            result.add(parsed.value)
            idx = parsed.nextIndex
        }
        return result
    }

    private fun looksLikeUrl(s: String): Boolean {
        val lower = s.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            (!s.contains(' ') && Regex("""^[a-z0-9-]+(\.[a-z0-9-]+)+(/.*)?$""", RegexOption.IGNORE_CASE).matches(s))
    }

    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }
}
