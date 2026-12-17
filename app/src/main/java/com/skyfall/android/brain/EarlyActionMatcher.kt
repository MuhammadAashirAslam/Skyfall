package com.skyfall.android.brain

/**
 * Matches safe, idempotent mid-sentence app/URL opening clauses from live partial transcripts
 * so Skyfall can launch targets while the user is still speaking.
 */
data class EarlyAction(
    val command: SkyfallCommand,
    val targetKey: String,
    val displayLabel: String,
)

object EarlyActionMatcher {

    private val POLITE_PREFIX = Regex(
        """^(?:(?:hey|hi|ok|okay)\s+skyfall[,\s]+|skyfall[,\s]+|please\s+|can you\s+|could you\s+|would you\s+)+""",
        RegexOption.IGNORE_CASE,
    )

    private val URL_WITH_CONTINUATION = Regex(
        """^(?:open|go\s+to|visit|navigate\s+to)\s+(https?://\S+|(?:[a-z0-9-]+\.)+[a-z]{2,})(?:\s+(?:and|then|to|search|find|click|tap|press|type|write|scroll|check|play|look|show|open|select|post|send|read|watch|message|reply)\b.*|,\s*.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val APP_WITH_CONTINUATION = Regex(
        """^(?:open|launch|start)\s+(?:the\s+|my\s+)?([A-Za-z0-9 .&+'-]{2,36}?)(?:\s+app)?(?:\s+(?:and|then|to|search|find|click|tap|press|type|write|send|compose|draft|scroll|check|play|watch|post|message|reply|read|show|look)\b.*|,\s*.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val SINGLE_WORD_APP = Regex(
        """^(?:open|launch|start)\s+(?:the\s+|my\s+)?([A-Za-z]+)(?:\s+app)?(?:\s+.*)?$""",
        RegexOption.IGNORE_CASE,
    )

    private val DOMAIN_LIKE = Regex(
        """^(?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/.*)?$""",
        RegexOption.IGNORE_CASE,
    )

    private val REJECTED_GENERIC_TARGETS = setOf(
        "it", "this", "that", "tab", "window", "link", "page",
        "email", "mail", "message", "photo", "video", "file",
        "document", "chat", "post", "menu", "app", "search",
        "settings menu", "new tab",
    )

    // Deliberately excludes prefix words like "google", "play", "microsoft", "samsung", "maps"
    // so "open google..." waits for "google maps" / "google drive" or a continuation boundary.
    private val UNAMBIGUOUS_SINGLE_WORD_APPS = setOf(
        "whatsapp",
        "linkedin",
        "gmail",
        "youtube",
        "instagram",
        "spotify",
        "settings",
        "chrome",
        "telegram",
        "discord",
        "slack",
        "reddit",
        "tiktok",
        "netflix",
        "amazon",
        "uber",
        "snapchat",
        "facebook",
        "messenger",
        "chatgpt",
        "notion",
        "outlook",
        "camera",
        "calculator",
        "calendar",
        "clock",
        "contacts",
        "photos",
        "messages",
    )

    fun targetKeyFor(cmd: SkyfallCommand): String? = when (cmd) {
        is SkyfallCommand.OpenApp -> {
            val normalized = InstantRouter.normalizeKnownAppName(cmd.name.trim()).lowercase()
            if (normalized.isEmpty()) null else "app:$normalized"
        }
        is SkyfallCommand.OpenUrl -> {
            val hostAndPath = cmd.url.trim()
                .lowercase()
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("www.")
                .trimEnd('/')
            if (hostAndPath.isEmpty()) null else "url:$hostAndPath"
        }
        else -> null
    }

    fun match(partial: String): EarlyAction? {
        val cleaned = POLITE_PREFIX.replaceFirst(partial.trim(), "").trim()
        if (cleaned.isEmpty()) return null

        // Rule 1: URL clause with continuation boundary.
        URL_WITH_CONTINUATION.matchEntire(cleaned)?.let { m ->
            val rawUrl = m.groupValues[1].trim().trimEnd(',', '.', ';')
            val url = if (rawUrl.startsWith("http://", ignoreCase = true) ||
                rawUrl.startsWith("https://", ignoreCase = true)
            ) {
                rawUrl
            } else {
                "https://$rawUrl"
            }
            val cmd = SkyfallCommand.OpenUrl(url)
            val key = targetKeyFor(cmd) ?: return null
            val displayHost = url
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("www.")
                .substringBefore('/')
            return EarlyAction(command = cmd, targetKey = key, displayLabel = displayHost)
        }

        // Rule 2: Any app clause followed by a continuation boundary.
        APP_WITH_CONTINUATION.matchEntire(cleaned)?.let { m ->
            val candidate = m.groupValues[1].trim()
            val candidateLower = candidate.lowercase()
            val wordCount = candidate.split(Regex("""\s+""")).count { it.isNotEmpty() }
            if (candidate.isNotEmpty() &&
                wordCount in 1..3 &&
                candidateLower !in REJECTED_GENERIC_TARGETS &&
                !DOMAIN_LIKE.matches(candidate)
            ) {
                val normalized = InstantRouter.normalizeKnownAppName(candidate)
                val cmd = SkyfallCommand.OpenApp(normalized)
                val key = targetKeyFor(cmd) ?: return null
                return EarlyAction(command = cmd, targetKey = key, displayLabel = normalized)
            }
        }

        // Rule 3: Unambiguous single-word known app (immediate mid-sentence trigger).
        SINGLE_WORD_APP.matchEntire(cleaned)?.let { m ->
            val word = m.groupValues[1].trim().lowercase()
            if (word in UNAMBIGUOUS_SINGLE_WORD_APPS) {
                val normalized = InstantRouter.normalizeKnownAppName(word)
                val cmd = SkyfallCommand.OpenApp(normalized)
                val key = targetKeyFor(cmd) ?: return null
                return EarlyAction(command = cmd, targetKey = key, displayLabel = normalized)
            }
        }

        return null
    }
}
