package com.skyfall.android.brain

import com.skyfall.android.core.ScreenObservation
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object InstantRouter {

    data class InstantPlan(
        val commands: List<SkyfallCommand>,
        val description: String,
        val continueWithLlm: Boolean = false,
    )

    private val POLITE_PREFIX = Regex(
        """^(?:(?:hey|hi|ok|okay)\s+skyfall[,\s]+|skyfall[,\s]+|please\s+|can you\s+|could you\s+|would you\s+)+""",
        RegexOption.IGNORE_CASE,
    )
    private val POLITE_SUFFIX = Regex("""[\s,]+please[.!]*$""", RegexOption.IGNORE_CASE)

    private val EMAIL_REGEX = Regex("""\b([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b""")
    private val EMAIL_TRIGGER = Regex(
        """\b(?:email|e-mail|mail|compose\s+(?:an?\s+)?email|write\s+(?:an?\s+)?email|send\s+(?:an?\s+)?email|draft\s+(?:an?\s+)?email)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLICIT_SEND_SUFFIX = Regex(
        """(?:\s*,?\s*(?:and\s+(?:then\s+)?(?:click|tap|press|hit)?\s*send(?:\s+it)?|then\s+(?:click|tap|press)?\s*send(?:\s+it)?|click\s+send|tap\s+send|press\s+send|send\s+it))[.!]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBJECT_CLAUSE = Regex(
        """\b(?:with\s+)?subject\s+["']?([^"']+?)["']?(?=\s+(?:saying|that|body|with\s+body|:)\b|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val BODY_MARKER = Regex(
        """\b(?:saying|that\s+says|that|with\s+(?:the\s+)?body|body|message)\b\s*:?\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val ABOUT_MARKER = Regex(
        """\babout\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val SITE_AND_SEARCH = Regex(
        """^(?:go\s+to|open|visit|navigate\s+to|launch)\s+(.+?)\s+(?:and|then)\s+search(?:\s+for)?\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val SEARCH_SITE_FOR = Regex(
        """^search\s+([a-z0-9.\s-]+?)\s+for\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val DIRECT_URL = Regex(
        """^(?:open|go\s+to|visit|navigate\s+to)\s+(https?://\S+|(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?)$""",
        RegexOption.IGNORE_CASE,
    )
    private val DIRECT_OPEN_APP = Regex(
        """^(?:open|launch|start)\s+(?:the\s+|my\s+)?([A-Za-z0-9 .&+'-]{1,40}?)(?:\s+app)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val TASKY_WORDS = Regex(
        """\b(?:and|then|to|for|from|with|about|that|which|if|find|check|read|reply|send|delete|remove|buy|pay|turn|set)\b|[,;!?]""",
        RegexOption.IGNORE_CASE,
    )
    private val SCROLL_CMD = Regex("""^scroll\s+(down|up|left|right)$""", RegexOption.IGNORE_CASE)
    private val TAP_ELEMENT = Regex(
        """^(?:tap|click|press)\s+(?:on\s+|the\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val TYPE_CMD = Regex("""^type\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val ARTICLE_START = Regex("""^(?:a|an|the|my|some|this|that)\b""", RegexOption.IGNORE_CASE)

    private val KNOWN_SITES = setOf(
        "youtube", "youtube.com", "www.youtube.com",
        "google", "google.com", "www.google.com",
        "amazon", "amazon.com", "www.amazon.com",
        "wikipedia", "wikipedia.org", "en.wikipedia.org",
        "reddit", "reddit.com", "www.reddit.com",
        "github", "github.com",
        "google maps", "maps", "maps.google.com",
        "spotify", "spotify.com", "open.spotify.com",
        "bing", "bing.com",
        "duckduckgo", "duckduckgo.com",
        "twitter", "x", "x.com",
    )

    private val DOMAIN_LIKE = Regex("""^(?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/.*)?$""", RegexOption.IGNORE_CASE)

    fun route(input: String, currentScreen: ScreenObservation? = null): InstantPlan? {
        val cleaned = normalizePrompt(input)
        if (cleaned.isEmpty()) return null

        tryEmailPlan(cleaned)?.let { return it }
        tryWebsiteSearchPlan(cleaned)?.let { return it }
        tryAppSearchPlan(cleaned)?.let { return it }
        tryDirectUrlPlan(cleaned)?.let { return it }
        tryNavOrScrollPlan(cleaned)?.let { return it }
        tryTypePlan(cleaned)?.let { return it }
        tryTapElementPlan(cleaned, currentScreen)?.let { return it }
        tryDirectAppPlan(cleaned)?.let { return it }

        return null
    }

    private fun normalizePrompt(input: String): String {
        var s = input.trim()
        s = POLITE_PREFIX.replaceFirst(s, "").trim()
        s = POLITE_SUFFIX.replaceFirst(s, "").trim()
        return s.trimEnd('.', '!')
    }

    private fun tryEmailPlan(input: String): InstantPlan? {
        val emailMatch = EMAIL_REGEX.find(input) ?: return null
        if (!EMAIL_TRIGGER.containsMatchIn(input)) return null

        val recipient = emailMatch.groupValues[1]
        val hasExplicitSend = EXPLICIT_SEND_SUFFIX.containsMatchIn(input)
        val withoutSend = if (hasExplicitSend) {
            EXPLICIT_SEND_SUFFIX.replaceFirst(input, "").trim()
        } else {
            input
        }

        val afterEmail = withoutSend.substring(emailMatch.range.last + 1).trim()
        val explicitSubject = SUBJECT_CLAUSE.find(afterEmail)?.groupValues?.get(1)?.trim()

        val bodyRaw = when {
            BODY_MARKER.containsMatchIn(afterEmail) -> {
                BODY_MARKER.find(afterEmail)!!.groupValues[1].trim()
            }
            ABOUT_MARKER.containsMatchIn(afterEmail) && explicitSubject == null -> {
                ABOUT_MARKER.find(afterEmail)!!.groupValues[1].trim()
            }
            else -> {
                SUBJECT_CLAUSE.replaceFirst(afterEmail, "").trim()
            }
        }.trim('"', '\'', ' ')

        val body = bodyRaw.ifBlank { "" }
        val subject = explicitSubject?.ifBlank { null } ?: inferSubject(body)

        val desc = if (hasExplicitSend) {
            "Composing email to $recipient (waiting to confirm send)"
        } else {
            "Composing email to $recipient"
        }
        return InstantPlan(
            commands = listOf(SkyfallCommand.ComposeEmail(recipient, subject, body)),
            description = desc,
            continueWithLlm = hasExplicitSend,
        )
    }

    private fun inferSubject(body: String): String {
        if (body.isBlank()) return "Hello"
        val words = body.replace(Regex("""[?!.,;:]+$"""), "")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() }
        val chosen = words.take(5).joinToString(" ")
        val capped = if (chosen.length > 48) chosen.take(45).trimEnd() + "..." else chosen
        return capped.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun tryWebsiteSearchPlan(input: String): InstantPlan? {
        SITE_AND_SEARCH.matchEntire(input)?.let { m ->
            val siteRaw = m.groupValues[1].trim()
            val query = m.groupValues[2].trim().trim('"', '\'')
            if (query.isNotEmpty() && isWebsiteTarget(siteRaw)) {
                val url = buildSiteSearchUrl(siteRaw, query)
                return InstantPlan(
                    commands = listOf(SkyfallCommand.OpenUrl(url)),
                    description = "Searching ${siteDisplayName(siteRaw)} for \"$query\"",
                )
            }
        }

        SEARCH_SITE_FOR.matchEntire(input)?.let { m ->
            val siteRaw = m.groupValues[1].trim()
            val query = m.groupValues[2].trim().trim('"', '\'')
            if (query.isNotEmpty() && isWebsiteTarget(siteRaw)) {
                val url = buildSiteSearchUrl(siteRaw, query)
                return InstantPlan(
                    commands = listOf(SkyfallCommand.OpenUrl(url)),
                    description = "Searching ${siteDisplayName(siteRaw)} for \"$query\"",
                )
            }
        }
        return null
    }

    private fun tryAppSearchPlan(input: String): InstantPlan? {
        val m = SITE_AND_SEARCH.matchEntire(input) ?: return null
        val appRaw = m.groupValues[1].trim()
        val query = m.groupValues[2].trim().trim('"', '\'')
        if (query.isEmpty() || isWebsiteTarget(appRaw)) return null
        val appName = cleanAppName(appRaw)
        if (appName.isEmpty() || appName.split(Regex("""\s+""")).size > 3) return null
        return InstantPlan(
            commands = listOf(
                SkyfallCommand.OpenApp(appName),
                SkyfallCommand.SearchInApp(query),
            ),
            description = "Opening $appName and searching \"$query\"",
        )
    }

    private fun tryDirectUrlPlan(input: String): InstantPlan? {
        val m = DIRECT_URL.matchEntire(input) ?: return null
        val rawUrl = m.groupValues[1].trim()
        val normalized = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) {
            rawUrl
        } else {
            "https://$rawUrl"
        }
        return InstantPlan(
            commands = listOf(SkyfallCommand.OpenUrl(normalized)),
            description = "Opening $rawUrl",
        )
    }

    private fun tryDirectAppPlan(input: String): InstantPlan? {
        val m = DIRECT_OPEN_APP.matchEntire(input) ?: return null
        val candidate = m.groupValues[1].trim()
        if (candidate.isEmpty()) return null
        if (TASKY_WORDS.containsMatchIn(candidate)) return null
        if (candidate.split(Regex("""\s+""")).size > 4) return null
        if (candidate.lowercase() in setOf("it", "this", "that", "tab", "window", "link", "page")) return null
        if (DOMAIN_LIKE.matches(candidate)) return null

        val normalized = normalizeKnownAppName(candidate)
        return InstantPlan(
            commands = listOf(SkyfallCommand.OpenApp(normalized)),
            description = "Opening $normalized",
        )
    }

    private fun tryNavOrScrollPlan(input: String): InstantPlan? {
        SCROLL_CMD.matchEntire(input)?.let { m ->
            val dir = m.groupValues[1].lowercase()
            return InstantPlan(
                commands = listOf(SkyfallCommand.Scroll(dir)),
                description = "Scrolling $dir",
            )
        }
        val low = input.lowercase().trim()
        return when (low) {
            "back", "go back" -> InstantPlan(listOf(SkyfallCommand.GlobalNav("back")), "Going back")
            "home", "go home", "go to home", "go to home screen" ->
                InstantPlan(listOf(SkyfallCommand.GlobalNav("home")), "Going home")
            "recents", "recent apps", "open recents", "show recents" ->
                InstantPlan(listOf(SkyfallCommand.GlobalNav("recents")), "Opening recents")
            "notifications", "open notifications", "show notifications" ->
                InstantPlan(listOf(SkyfallCommand.GlobalNav("notifications")), "Opening notifications")
            "enter", "press enter", "hit enter" ->
                InstantPlan(listOf(SkyfallCommand.PressEnter), "Pressing enter")
            else -> null
        }
    }

    private fun tryTypePlan(input: String): InstantPlan? {
        val m = TYPE_CMD.matchEntire(input) ?: return null
        val rest = m.groupValues[1].trim()
        if (rest.isEmpty()) return null
        val quoted = if ((rest.startsWith('"') && rest.endsWith('"') && rest.length >= 2) ||
            (rest.startsWith('\'') && rest.endsWith('\'') && rest.length >= 2)
        ) {
            rest.substring(1, rest.length - 1)
        } else {
            if (ARTICLE_START.containsMatchIn(rest) && TASKY_WORDS.containsMatchIn(rest)) return null
            rest
        }
        if (quoted.isEmpty()) return null
        return InstantPlan(
            commands = listOf(SkyfallCommand.TypeText(null, quoted)),
            description = "Typing \"${quoted.take(32)}\"",
        )
    }

    private fun tryTapElementPlan(input: String, screen: ScreenObservation?): InstantPlan? {
        if (screen == null) return null
        val m = TAP_ELEMENT.matchEntire(input) ?: return null
        val target = m.groupValues[1].trim().trim('"', '\'')
        if (target.isEmpty() || target.split(Regex("""\s+""")).size > 4) return null
        val match = TreeCompressor.findBestElement(screen, target) ?: return null
        val label = match.label.ifBlank { target }
        return InstantPlan(
            commands = listOf(SkyfallCommand.TapIndex(match.index)),
            description = "Tapping \"$label\"",
        )
    }

    private fun isWebsiteTarget(site: String): Boolean {
        val low = site.lowercase().trim()
        return low in KNOWN_SITES || DOMAIN_LIKE.matches(low)
    }

    private fun siteDisplayName(site: String): String {
        val low = site.lowercase().trim().removePrefix("https://").removePrefix("http://").removePrefix("www.")
        return when {
            low.startsWith("youtube") -> "YouTube"
            low.startsWith("google maps") || low == "maps" || low.startsWith("maps.google") -> "Google Maps"
            low.startsWith("google") -> "Google"
            low.startsWith("amazon") -> "Amazon"
            low.startsWith("wikipedia") -> "Wikipedia"
            low.startsWith("reddit") -> "Reddit"
            low.startsWith("github") -> "GitHub"
            low.startsWith("spotify") -> "Spotify"
            low.startsWith("duckduckgo") -> "DuckDuckGo"
            low.startsWith("bing") -> "Bing"
            low == "x" || low.startsWith("twitter") || low.startsWith("x.com") -> "X"
            else -> low
        }
    }

    private fun buildSiteSearchUrl(site: String, query: String): String {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val low = site.lowercase().trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        return when {
            low == "youtube" || low.startsWith("youtube.") ->
                "https://www.youtube.com/results?search_query=$encoded"
            low == "google" || low.startsWith("google.") && !low.contains("maps") ->
                "https://www.google.com/search?q=$encoded"
            low == "amazon" || low.startsWith("amazon.") ->
                "https://www.amazon.com/s?k=$encoded"
            low == "wikipedia" || low.startsWith("wikipedia.") || low == "en.wikipedia.org" ->
                "https://en.wikipedia.org/wiki/Special:Search?search=$encoded"
            low == "reddit" || low.startsWith("reddit.") ->
                "https://www.reddit.com/search/?q=$encoded"
            low == "github" || low.startsWith("github.") ->
                "https://github.com/search?q=$encoded"
            low == "google maps" || low == "maps" || low.startsWith("maps.google") ->
                "https://www.google.com/maps/search/?api=1&query=$encoded"
            low == "spotify" || low.startsWith("spotify.") || low == "open.spotify.com" ->
                "https://open.spotify.com/search/$encoded"
            low == "bing" || low.startsWith("bing.") ->
                "https://www.bing.com/search?q=$encoded"
            low == "duckduckgo" || low.startsWith("duckduckgo.") ->
                "https://duckduckgo.com/?q=$encoded"
            low == "x" || low == "twitter" || low.startsWith("x.com") || low.startsWith("twitter.") ->
                "https://x.com/search?q=$encoded"
            else -> {
                val host = low.substringBefore('/')
                val siteEncoded = URLEncoder.encode("site:$host $query", StandardCharsets.UTF_8.name())
                "https://www.google.com/search?q=$siteEncoded"
            }
        }
    }

    private fun cleanAppName(raw: String): String {
        return raw.trim()
            .replace(Regex("""^(?:the|my)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+app$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .let(::normalizeKnownAppName)
    }

    internal fun normalizeKnownAppName(raw: String): String {
        return when (raw.lowercase()) {
            "gmail" -> "Gmail"
            "whatsapp" -> "WhatsApp"
            "settings" -> "Settings"
            "youtube" -> "YouTube"
            "chrome" -> "Chrome"
            "maps", "google maps" -> "Maps"
            "spotify" -> "Spotify"
            "messages" -> "Messages"
            "camera" -> "Camera"
            "clock" -> "Clock"
            "calendar" -> "Calendar"
            "contacts" -> "Contacts"
            "play store" -> "Play Store"
            "linkedin" -> "LinkedIn"
            "instagram" -> "Instagram"
            "telegram" -> "Telegram"
            "discord" -> "Discord"
            "slack" -> "Slack"
            "reddit" -> "Reddit"
            "tiktok" -> "TikTok"
            "netflix" -> "Netflix"
            "amazon" -> "Amazon"
            "uber" -> "Uber"
            "snapchat" -> "Snapchat"
            "facebook" -> "Facebook"
            "messenger" -> "Messenger"
            "chatgpt" -> "ChatGPT"
            "notion" -> "Notion"
            "outlook" -> "Outlook"
            "calculator" -> "Calculator"
            "photos" -> "Photos"
            "drive", "google drive" -> "Drive"
            "keep", "google keep" -> "Keep"
            "files" -> "Files"
            "phone" -> "Phone"
            "x", "twitter" -> "X"
            else -> raw
        }
    }
}
