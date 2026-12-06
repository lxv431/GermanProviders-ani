package com.bnyro

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.jsoup.nodes.Element

open class Aniworld : MainAPI() {
    override var mainUrl = "https://aniworld.to"
    override var name = "Aniworld"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val hasMainPage = true
    override var lang = "de"

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val document = app.get(mainUrl).document
        val homePageLists = document.select("div.carousel").map { ele ->
            val header = ele.selectFirst("h2")?.text() ?: return@map null
            val items = ele.select("div.coverListItem").mapNotNull {
                it.toSearchResult()
            }
            HomePageList(header, items).takeIf { items.isNotEmpty() }
        }.filterNotNull()
        return newHomePageResponse(homePageLists, hasNext = false)
    }    override suspend fun search(query: String): List<SearchResponse> {
        val resp = app.post(
            "$mainUrl/ajax/search",
            data = mapOf("keyword" to query),
            referer = "$mainUrl/search",
            headers = mapOf("x-requested-with" to "XMLHttpRequest")
        )
        return resp.parsed<SearchResp>().filter {
            !it.link.contains("episode-") && !it.link.contains("staffel-") &&
                it.link.contains("/anime/")
        }.map {
            newTvSeriesSearchResponse(
                it.title?.replace(Regex("</?em>"), "") ?: "",
                fixUrl(it.link.replace("/anime/stream/", "/anime/")),
                TvType.TvSeries
            )
        }
    }    override suspend fun load(url: String): LoadResponse? {
        val fixedUrl = url.replace("/anime/stream/", "/anime/")
        val document = app.get(fixedUrl).document
        val title = document.selectFirst("h1")?.text() ?: return null
        val poster = fixUrlNull(document.selectFirst("meta[property=og:image]")?.attr("content"))
        val tags = document.select("a[href*=/genre/]").map { it.text() }.distinct()
        val year = document.selectFirst("a[href*=/jahr/]")?.text()?.toIntOrNull()
        val description = document.select("p").maxByOrNull { it.text().length }?.text()
        val actors = document.select("a[href*=/schauspieler/]").map { it.text() }

        val seasonUrls = document.select("a[href]").map { fixUrl(it.attr("href")) }
            .filter { Regex("/anime/[^/]+/staffel-\\d+$").containsMatchIn(it) }
            .distinct()

        val episodes = seasonUrls.amap { seasonUrl ->
            val seasonNr = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull()
            app.get(seasonUrl).document.select("table tbody tr").mapNotNull { row ->
                val href = row.selectFirst("a[href*=/episode-]")?.attr("href") ?: return@mapNotNull null
                newEpisode(fixUrl(href)) {
                    this.season = seasonNr
                    this.episode = Regex("episode-(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                    this.name = row.selectFirst("strong, b")?.text()
                }
            }
        }.flatten()

        return newTvSeriesLoadResponse(title, fixedUrl, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.year = year
            this.plot = description
            this.tags = tags
            addActors(actors)
        }
    }    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document

        document.select("button.hb-host-item[data-play-url]").amap { btn ->
            val provider = btn.attr("data-provider-name").ifBlank { "Aniworld" }
            val lang = btn.attr("data-language-label")
            val name = if (lang.isBlank()) provider else "$provider [$lang]"

            val redirectUrl = app.get(fixUrl(btn.attr("data-play-url")), referer = data).url

            loadExtractor(redirectUrl, data, subtitleCallback) { link ->
                val linkWithFixedName = runBlocking {
                    newExtractorLink(
                        source = provider,
                        name = name,
                        url = link.url
                    ) {
                        referer = link.referer
                        quality = link.quality
                        type = link.type
                        headers = link.headers
                        extractorData = link.extractorData
                    }
                }
                callback.invoke(linkWithFixedName)
            }
        }
        return true
    }    private fun Element.toSearchResult(): TvSeriesSearchResponse? {
        val href = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val title = this.selectFirst("h3")?.text() ?: return null
        val posterUrl = fixUrlNull(this.selectFirst("img")?.attr("data-src"))
        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
            this.posterUrl = posterUrl
        }
    }

    private class SearchResp : ArrayList<SearchItem>()

    private data class SearchItem(
        @JsonProperty("link") val link: String,
        @JsonProperty("title") val title: String? = null,
    )
}