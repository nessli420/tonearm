package io.github.nessli420.tonearm

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** Music under free licenses. There is no api, so songs are read from the site's pages. */
public class FreeMusicArchive internal constructor(http: OkHttpClient, private val site: HttpUrl) : Source {
    public constructor(http: OkHttpClient) : this(http, "https://freemusicarchive.org".toHttpUrl())

    override val id: SourceId get() = SourceId.FREE_MUSIC_ARCHIVE
    private val web = Web(http, id)

    override fun search(query: String, limit: Int): List<Track> =
        songs(web.text(get(site.newBuilder().addPathSegment("search").addQueryParameter("quicksearch", query).build().toString()))).take(limit)

    override fun owns(link: HttpUrl): Boolean =
        link.host.removePrefix("www.") == "freemusicarchive.org" && link.pathSegments.filter { it.isNotEmpty() }.let { it.size == 4 && it[0] == "music" }

    override fun track(link: HttpUrl): Track {
        val name = link.pathSegments.last { it.isNotEmpty() }
        val page = web.text(get(site.newBuilder().encodedPath(link.encodedPath).build().toString()))
        return songs(page).firstOrNull { it.id == name } ?: web.fail(Reason.UNREADABLE, "no song on the page")
    }

    /** Asks nothing: the address follows from the id, so a song that is gone only shows when its link is opened. */
    override fun streams(id: String): Streams {
        if (!SONG_ID.matches(id)) web.fail(Reason.GONE, "not a song id")
        return Streams(listOf(AudioStream(site.newBuilder().addPathSegments("track/$id/stream/").build().toString(), Codec.MP3)))
    }

    private fun songs(page: String): List<Track> {
        val rows = SONG.findAll(page).toList()
        return rows.mapIndexedNotNull { at, row ->
            val song = web.parse(unescapeHtml(row.groupValues[1]))
            val id = song.string("handle")?.takeIf(SONG_ID::matches) ?: return@mapIndexedNotNull null
            // the length only stands in the row's own text
            val rest = page.substring(row.range.last, rows.getOrNull(at + 1)?.range?.first ?: page.length)
            Track(this.id, id, song.string("title").orEmpty(), song.string("artistName").orEmpty(), null,
                Regex(">\\s*((?:\\d{1,2}:)?\\d{1,3}:\\d{2})\\s*<").find(rest)?.let { seconds(it.groupValues[1]) }, null, song.string("url"))
        }.distinctBy { it.id }
    }

    private companion object {
        val SONG = Regex("data-track-info='([^']*)'")
        val SONG_ID = Regex("[\\w.\\-]{1,200}")
    }
}
