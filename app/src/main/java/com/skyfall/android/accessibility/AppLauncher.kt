package com.skyfall.android.accessibility

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

data class InstalledApp(
    val packageName: String,
    val label: String,
)

/**
 * Resolves human-friendly app names and common aliases to launchable Android packages.
 */
object AppLauncher {

    private val ALIASES: Map<String, List<String>> = mapOf(
        "gmail" to listOf("com.google.android.gm"),
        "mail" to listOf("com.google.android.gm"),
        "email" to listOf("com.google.android.gm"),
        "youtube" to listOf("com.google.android.youtube"),
        "yt" to listOf("com.google.android.youtube"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "wa" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "chrome" to listOf("com.android.chrome"),
        "maps" to listOf("com.google.android.apps.maps"),
        "google maps" to listOf("com.google.android.apps.maps"),
        "settings" to listOf("com.android.settings"),
        "camera" to listOf(
            "com.google.android.GoogleCamera",
            "com.sec.android.app.camera",
            "com.android.camera2",
            "com.android.camera",
            "com.oplus.camera",
            "com.oneplus.camera",
        ),
        "clock" to listOf(
            "com.google.android.deskclock",
            "com.sec.android.app.clockpackage",
            "com.android.deskclock",
        ),
        "calendar" to listOf(
            "com.google.android.calendar",
            "com.samsung.android.calendar",
            "com.android.calendar",
        ),
        "spotify" to listOf("com.spotify.music"),
        "instagram" to listOf("com.instagram.android"),
        "ig" to listOf("com.instagram.android"),
        "telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "tg" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
    )

    fun installedApps(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved
            .distinctBy { it.activityInfo.packageName }
            .map { info ->
                InstalledApp(
                    packageName = info.activityInfo.packageName,
                    label = info.loadLabel(pm).toString().trim(),
                )
            }
    }

    fun resolvePackage(context: Context, nameOrPackage: String): String? {
        val raw = nameOrPackage.trim()
        if (raw.isEmpty()) return null

        val pm = context.packageManager
        // Direct package name check
        if (raw.contains('.') && pm.getLaunchIntentForPackage(raw) != null) {
            return raw
        }

        val normalized = normalize(raw)
        // Check built-in alias table first
        ALIASES[raw.lowercase()]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }
        ALIASES[normalized]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }

        val apps = installedApps(context)
        return resolveFromList(raw, apps)
    }

    internal fun resolveFromList(query: String, apps: List<InstalledApp>): String? {
        val rawLower = query.trim().lowercase()
        val normQuery = normalize(query)
        if (normQuery.isEmpty()) return null

        // 1. Exact label match (case-insensitive)
        apps.firstOrNull { it.label.equals(rawLower, ignoreCase = true) }?.let { return it.packageName }
        apps.firstOrNull { normalize(it.label) == normQuery }?.let { return it.packageName }

        // 2. Prefix match
        apps.firstOrNull { it.label.lowercase().startsWith(rawLower) }?.let { return it.packageName }
        apps.firstOrNull { normalize(it.label).startsWith(normQuery) }?.let { return it.packageName }

        // 3. Contains match (prefer shortest label)
        apps.filter { it.label.lowercase().contains(rawLower) || normalize(it.label).contains(normQuery) }
            .minByOrNull { it.label.length }
            ?.let { return it.packageName }

        // 4. Fuzzy edit-distance fallback on normalized labels
        var bestPkg: String? = null
        var bestDist = Int.MAX_VALUE
        val maxAllowed = (normQuery.length / 3).coerceIn(1, 2)
        for (app in apps) {
            val normLabel = normalize(app.label)
            if (normLabel.isEmpty()) continue
            val dist = levenshtein(normQuery, normLabel)
            if (dist <= maxAllowed && dist < bestDist) {
                bestDist = dist
                bestPkg = app.packageName
            }
        }
        return bestPkg
    }

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]"), "")

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(
                    curr[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
