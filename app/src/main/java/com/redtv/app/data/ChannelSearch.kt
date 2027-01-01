package com.redtv.app.data

/** League-aware search without changing the provider catalog or saved channel settings. */
object ChannelSearch {
    private val leagues = setOf("nba", "wnba", "nfl", "nhl", "mlb", "ncaa", "ncaab", "ncaaf", "ufc", "mls", "wwe")
    private val words = Regex("[\\p{L}\\p{N}]+")
    // Feed labels often append numbers or video quality directly to the acronym, e.g. NBA01HD.
    private const val suffix = "(?:[0-9]+)?(?:tv)?(?:fhd|uhd|hd|sd|4k)?(?![\\p{L}\\p{N}])"
    private fun leaguePattern(token: String) =
        Regex("(^|[^\\p{L}\\p{N}])" + token + suffix, RegexOption.IGNORE_CASE)
    private val patterns = leagues.associateWith { leaguePattern(it) }
    private val wnba = Regex("(^|[^\\p{L}\\p{N}])w[\\s.\\-]*n[\\s.\\-]*b[\\s.\\-]*a", RegexOption.IGNORE_CASE)
    private val fullWnba = Regex("\\bwomen(?:['\\u2019]s|s)?\\s+national\\s+basketball\\s+association\\b", RegexOption.IGNORE_CASE)

    fun isExcluded(vararg labels: String): Boolean =
        labels.any { wnba.containsMatchIn(it) || fullWnba.containsMatchIn(it) }

    fun matcher(rawQuery: String): (String, String) -> Boolean {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return { _, _ -> true }
        val terms = words.findAll(query).map { it.value }.toList()
        if (terms.none { it in leagues }) return { name, category ->
            name.contains(query, true) || category.contains(query, true)
        }
        return { name, category ->
            terms.all { token ->
                val pattern = patterns[token]
                if (pattern != null) pattern.containsMatchIn(name) || pattern.containsMatchIn(category)
                else name.contains(token, true) || category.contains(token, true)
            }
        }
    }
}
