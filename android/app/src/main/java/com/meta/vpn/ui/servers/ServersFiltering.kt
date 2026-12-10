package com.meta.vpn.ui.servers

import com.meta.vpn.data.ServerCountry
import com.meta.vpn.data.ServerLeaf

/**
 * Pure Servers-screen logic — no Android framework, no coroutines —
 * so it is unit-testable on the host JVM (see ServersFilteringTest).
 *
 * Rules (SPEC.md §2.4 / §5.1, mirrored from www/app.js):
 *  - Search matches, case-insensitively, across node label, country
 *    name and server id.
 *  - Region filter is by country region; countries with no known
 *    region match no region filter (they still show under ALL).
 *  - Favorites = starred OR pinned.
 *  - A country group is shown when it passes the region filter and
 *    (when searching) has at least one visible row.
 */

/** Region filter keys — the same strings www/app.js uses in data-region. */
enum class ServerRegion(val key: String) {
    ALL("all"),
    FAVORITES("favorites"),
    EUROPE("europe"),
    ASIA("asia"),
    AMERICA("america"),
}

private val LATIN_DIGITS = "0123456789"
private val PERSIAN_DIGITS = "۰۱۲۳۴۵۶۷۸۹"

/** Converts Latin digits in [text] to Persian digits (SPEC §0). */
fun faDigits(text: String): String = buildString(text.length) {
    for (ch in text) {
        val idx = LATIN_DIGITS.indexOf(ch)
        append(if (idx >= 0) PERSIAN_DIGITS[idx] else ch)
    }
}

fun faNum(value: Number): String = faDigits(value.toString())

/**
 * Featured-card title cleanup (www/app.js): strips a trailing
 * " ۰N" suffix from the node label, e.g. "node ۰۱" → "node".
 */
fun featuredTitleCity(city: String): String =
    city.replace(Regex(" ۰\\d$"), "")

/**
 * Featured-card title. With Alpha-style short names the leaf city already
 * starts with the country name (e.g. city "آلمان ۱- 🆑"), so prefixing the
 * country again would render "آلمان - آلمان ۱- 🆑". Show just the city
 * then; with old "Country · brand" names the city is the brand only, so
 * keep the "Country - brand" form.
 */
fun featuredTitle(countryName: String, countryFlag: String, city: String): String {
    val titleCity = featuredTitleCity(city)
    return if (titleCity.startsWith(countryName)) "$countryFlag $titleCity"
    else "$countryFlag $countryName - $titleCity"
}

fun matchesServerFilters(
    leaf: ServerLeaf,
    country: ServerCountry?,
    query: String,
    region: ServerRegion,
    starredIds: Set<String>,
): Boolean {
    val q = query.trim()
    if (q.isNotEmpty()) {
        val haystack = "${leaf.city} ${country?.name.orEmpty()} ${leaf.id}".lowercase()
        if (!haystack.contains(q.lowercase())) return false
    }
    return when (region) {
        ServerRegion.ALL -> true
        ServerRegion.FAVORITES -> leaf.id in starredIds || leaf.pinned
        ServerRegion.EUROPE,
        ServerRegion.ASIA,
        ServerRegion.AMERICA,
        -> country?.region == region.key
    }
}

/** One country group as rendered: its visible rows + its real total. */
data class VisibleCountryGroup(
    val country: ServerCountry,
    /** Rows matching the current filters. */
    val visibleLeaves: List<ServerLeaf>,
    /** Real number of servers in the group (unfiltered, SPEC §2.4.7). */
    val totalCount: Int,
)

/**
 * Groups in panel order, filtered per [matchesServerFilters]. A group
 * with no visible rows is dropped only while searching — otherwise it
 * stays (collapsed) and, when opened, shows the honest
 * «سروری با این مشخصات یافت نشد» line (SPEC §2.4.7).
 */
fun visibleGroups(
    countries: List<ServerCountry>,
    leaves: List<ServerLeaf>,
    query: String,
    region: ServerRegion,
    starredIds: Set<String>,
): List<VisibleCountryGroup> {
    val byCountry = leaves.groupBy { it.countryId }
    val searching = query.trim().isNotEmpty()
    return countries.mapNotNull { country ->
        if (region != ServerRegion.ALL && region != ServerRegion.FAVORITES &&
            country.region != region.key
        ) {
            return@mapNotNull null
        }
        val all = byCountry[country.id].orEmpty()
        val visible = all.filter { matchesServerFilters(it, country, query, region, starredIds) }
        if (searching && visible.isEmpty()) return@mapNotNull null
        VisibleCountryGroup(country, visible, all.size)
    }
}
