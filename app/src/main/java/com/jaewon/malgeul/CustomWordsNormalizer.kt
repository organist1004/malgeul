package com.jaewon.malgeul

import java.util.Locale

/**
 * Shared normalization and duplicate-detection rules for server CustomWords.
 *
 * Rule (matching iOS v1.1.6):
 * 1. Trim leading and trailing whitespace.
 * 2. Collapse consecutive internal whitespace characters into a single ASCII space.
 * 3. Compare case-insensitively with Locale.ROOT while preserving Unicode letters (e.g., Hangul).
 */
object CustomWordsNormalizer {

    private val whitespaceRegex = Regex("\\s+")

    fun displayTerm(raw: String): String =
        raw.trim().replace(whitespaceRegex, " ")

    fun normalize(raw: String): String =
        displayTerm(raw).lowercase(Locale.ROOT)

    fun findDuplicateHint(candidate: String, existing: List<String>): String? {
        val key = normalize(candidate)
        if (key.isEmpty()) return null
        return existing.firstOrNull { normalize(it) == key }
    }

    fun findExactDuplicateCorrection(
        from: String,
        to: String,
        existing: List<WordCorrection>
    ): WordCorrection? {
        val fromKey = normalize(from)
        val toKey = normalize(to)
        if (fromKey.isEmpty() || toKey.isEmpty()) return null
        return existing.firstOrNull {
            normalize(it.from) == fromKey && normalize(it.to) == toKey
        }
    }
}
