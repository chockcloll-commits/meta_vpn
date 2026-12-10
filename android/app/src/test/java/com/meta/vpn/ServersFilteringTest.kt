package com.meta.vpn

import com.meta.vpn.data.ServerCountry
import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.ui.servers.ServerRegion
import com.meta.vpn.ui.servers.ServersUiState
import com.meta.vpn.ui.servers.faDigits
import com.meta.vpn.ui.servers.faNum
import com.meta.vpn.ui.servers.featuredTitle
import com.meta.vpn.ui.servers.featuredTitleCity
import com.meta.vpn.ui.servers.matchesServerFilters
import com.meta.vpn.ui.servers.visibleGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Servers screen's pure logic
 * (ui/servers/ServersFiltering.kt) — the filtering, grouping and
 * formatting the ServersViewModel renders from.
 *
 * Runs under ./gradlew testDebugUnitTest on the host JVM. Fixtures are
 * synthetic (made-up server ids/labels) — never real server data.
 */
class ServersFilteringTest {

    private fun country(id: String, name: String, region: String) =
        ServerCountry(id = id, name = name, flag = "🌐", region = region, serverCount = 1)

    private fun leaf(id: String, countryId: String, city: String, pinned: Boolean = false) =
        ServerLeaf(id = id, countryId = countryId, city = city, pinned = pinned)

    // -- Persian digits ------------------------------------------------------

    @Test
    fun faDigits_convertsLatinDigits() {
        assertEquals("۱۲۳۴۵۶۷۸۹۰", faDigits("1234567890"))
        assertEquals("۴۲ms", faDigits("42ms"))
        assertEquals("۱ نود • دسترسی سریع", faDigits("1 نود • دسترسی سریع"))
    }

    @Test
    fun faNum_formatsNumbers() {
        assertEquals("۸۱", faNum(81))
        assertEquals("۰", faNum(0))
    }

    // -- featured title ------------------------------------------------------

    @Test
    fun featuredTitleCity_stripsTrailingPersianNumberSuffix() {
        // Faithful port of the web regex / ۰\d$/ — it strips a trailing
        // space + Persian ۰ + LATIN digit only (JS \d is ASCII-only, so
        // a fully-Persian " ۰۱" suffix is left as-is, exactly like the
        // web UI leaves it).
        assertEquals("node", featuredTitleCity("node ۰1"))
        assertEquals("node ۰۱", featuredTitleCity("node ۰۱"))
        assertEquals("node ۰", featuredTitleCity("node ۰"))
    }

    @Test
    fun featuredTitleCity_keepsPlainLabels() {
        assertEquals("laada-ipfind", featuredTitleCity("laada-ipfind"))
        assertEquals("آلمان", featuredTitleCity("آلمان"))
    }

    @Test
    fun featuredTitle_noCountryDuplicationForShortNames() {
        // Alpha-style short name: city already starts with the country.
        assertEquals("🇩🇪 آلمان ۱- 🆑", featuredTitle("آلمان", "🇩🇪", "آلمان ۱- 🆑"))
        assertEquals("🇬🇧 انگلیس ۵", featuredTitle("انگلیس", "🇬🇧", "انگلیس ۵"))
    }

    @Test
    fun featuredTitle_keepsCountryPrefixForBrandOnlyCity() {
        // Old "Country · brand" names: city is the brand only.
        assertEquals("🇩🇪 آلمان - laada-ipfind", featuredTitle("آلمان", "🇩🇪", "laada-ipfind"))
    }

    // -- search ---------------------------------------------------------------

    @Test
    fun search_matchesLabelCaseInsensitively() {
        val de = country("de", "آلمان", "europe")
        assertTrue(matchesServerFilters(leaf("1", "de", "laada-ipfind"), de, "LAADA", ServerRegion.ALL, emptySet()))
        assertTrue(matchesServerFilters(leaf("1", "de", "laada-ipfind"), de, "laada", ServerRegion.ALL, emptySet()))
        assertFalse(matchesServerFilters(leaf("1", "de", "laada-ipfind"), de, "tokyo", ServerRegion.ALL, emptySet()))
    }

    @Test
    fun search_matchesCountryNameAndServerId() {
        val de = country("de", "آلمان", "europe")
        assertTrue(matchesServerFilters(leaf("7", "de", "node-a"), de, "آلمان", ServerRegion.ALL, emptySet()))
        assertTrue(matchesServerFilters(leaf("7", "de", "node-a"), de, "7", ServerRegion.ALL, emptySet()))
        assertFalse(matchesServerFilters(leaf("7", "de", "node-a"), de, "8", ServerRegion.ALL, emptySet()))
    }

    // -- region / favorites ----------------------------------------------------

    @Test
    fun regionFilter_keepsOnlyMatchingCountries() {
        val de = country("de", "آلمان", "europe")
        val jp = country("jp", "ژاپن", "asia")
        assertTrue(matchesServerFilters(leaf("1", "de", "a"), de, "", ServerRegion.EUROPE, emptySet()))
        assertFalse(matchesServerFilters(leaf("2", "jp", "b"), jp, "", ServerRegion.EUROPE, emptySet()))
        assertTrue(matchesServerFilters(leaf("2", "jp", "b"), jp, "", ServerRegion.ASIA, emptySet()))
    }

    @Test
    fun regionFilter_unknownRegionMatchesNoRegionFilter() {
        val xx = country("xx", "نامشخص", "")
        assertFalse(matchesServerFilters(leaf("1", "xx", "a"), xx, "", ServerRegion.EUROPE, emptySet()))
        assertTrue(matchesServerFilters(leaf("1", "xx", "a"), xx, "", ServerRegion.ALL, emptySet()))
    }

    @Test
    fun favorites_matchesStarredOrPinned() {
        val de = country("de", "آلمان", "europe")
        assertTrue(matchesServerFilters(leaf("1", "de", "a"), de, "", ServerRegion.FAVORITES, setOf("1")))
        assertTrue(matchesServerFilters(leaf("2", "de", "b", pinned = true), de, "", ServerRegion.FAVORITES, emptySet()))
        assertFalse(matchesServerFilters(leaf("3", "de", "c"), de, "", ServerRegion.FAVORITES, emptySet()))
    }

    // -- grouping ---------------------------------------------------------------

    @Test
    fun visibleGroups_keepsPanelOrderAndTotals() {
        val countries = listOf(
            country("de", "آلمان", "europe"),
            country("jp", "ژاپن", "asia"),
        )
        val leaves = listOf(
            leaf("1", "de", "a"),
            leaf("2", "de", "b"),
            leaf("3", "jp", "c"),
        )
        val groups = visibleGroups(countries, leaves, "", ServerRegion.ALL, emptySet())
        assertEquals(listOf("de", "jp"), groups.map { it.country.id })
        assertEquals(2, groups[0].totalCount)
        assertEquals(2, groups[0].visibleLeaves.size)
        assertEquals(1, groups[1].totalCount)
    }

    @Test
    fun visibleGroups_searchDropsEmptyGroups() {
        val countries = listOf(
            country("de", "آلمان", "europe"),
            country("jp", "ژاپن", "asia"),
        )
        val leaves = listOf(leaf("1", "de", "a"), leaf("2", "jp", "b"))
        val groups = visibleGroups(countries, leaves, "b", ServerRegion.ALL, emptySet())
        assertEquals(listOf("jp"), groups.map { it.country.id })
    }

    @Test
    fun visibleGroups_regionFilterDropsOtherCountries() {
        val countries = listOf(
            country("de", "آلمان", "europe"),
            country("jp", "ژاپن", "asia"),
        )
        val leaves = listOf(leaf("1", "de", "a"), leaf("2", "jp", "b"))
        val groups = visibleGroups(countries, leaves, "", ServerRegion.ASIA, emptySet())
        assertEquals(listOf("jp"), groups.map { it.country.id })
    }

    @Test
    fun visibleGroups_favoritesKeepsEmptyGroupsWhenNotSearching() {
        // Web parity: without a search query a group with no visible
        // rows stays (collapsed); when opened it shows the honest
        // «سروری با این مشخصات یافت نشد» line.
        val countries = listOf(country("de", "آلمان", "europe"))
        val leaves = listOf(leaf("1", "de", "a"))
        val groups = visibleGroups(countries, leaves, "", ServerRegion.FAVORITES, emptySet())
        assertEquals(1, groups.size)
        assertTrue(groups[0].visibleLeaves.isEmpty())
        assertEquals(1, groups[0].totalCount)
    }

    // -- pinned section: starred servers go to the top (item 6) ---------

    private fun pinnedState(
        leaves: List<ServerLeaf>,
        starredIds: Set<String>,
        search: String = "",
        region: ServerRegion = ServerRegion.ALL,
    ) = ServersUiState(
        countries = listOf(country("de", "آلمان", "europe")),
        leaves = leaves,
        starredIds = starredIds,
        search = search,
        region = region,
    )

    @Test
    fun pinnedLeaves_starredFirstThenSuggested() {
        // List order: suggested (pinned) first, starred second and
        // third — the pinned section must still show starred on top,
        // in stable list order, then the suggested server.
        val state = pinnedState(
            leaves = listOf(
                leaf("1", "de", "a", pinned = true),
                leaf("2", "de", "b"),
                leaf("3", "de", "c"),
            ),
            starredIds = setOf("3", "2"),
        )
        assertEquals(listOf("2", "3", "1"), state.pinnedLeaves.map { it.id })
    }

    @Test
    fun pinnedLeaves_starredAlonePinsWithoutSuggested() {
        val state = pinnedState(
            leaves = listOf(leaf("1", "de", "a"), leaf("2", "de", "b")),
            starredIds = setOf("2"),
        )
        assertEquals(listOf("2"), state.pinnedLeaves.map { it.id })
    }

    @Test
    fun pinnedLeaves_suggestedAloneUnchanged() {
        val state = pinnedState(
            leaves = listOf(leaf("1", "de", "a", pinned = true), leaf("2", "de", "b")),
            starredIds = emptySet(),
        )
        assertEquals(listOf("1"), state.pinnedLeaves.map { it.id })
    }

    @Test
    fun pinnedLeaves_starredAndSuggestedIsOneRow() {
        val state = pinnedState(
            leaves = listOf(leaf("1", "de", "a", pinned = true), leaf("2", "de", "b")),
            starredIds = setOf("1"),
        )
        assertEquals(listOf("1"), state.pinnedLeaves.map { it.id })
    }

    @Test
    fun pinnedLeaves_filterStillHidesNonMatchingStarred() {
        // A starred server that does not match the search stays hidden
        // — starring pins to the top, it does not defeat the filter.
        val state = pinnedState(
            leaves = listOf(
                leaf("1", "de", "alpha", pinned = true),
                leaf("2", "de", "beta"),
            ),
            starredIds = setOf("2"),
            search = "alpha",
        )
        assertEquals(listOf("1"), state.pinnedLeaves.map { it.id })
    }
}
