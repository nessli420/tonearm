package io.github.nessli420.tonearm

import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What artists let everyone hear on their pages: mp3 at 128 kbps. An id here is the artist's number and the song's. */
public class Bandcamp internal constructor(http: OkHttpClient, private val api: String) : Source {
    public constructor(http: OkHttpClient) : this(http, "https://bandcamp.com")

    override val id: SourceId get() = SourceId.BANDCAMP
    private val web = Web(http, id)
    private val heard = Recent<AudioStream>(15 * 60_000L)

    /** The search doesn't tell how long songs are; [track] and [details] do. */
    override fun search(query: String, limit: Int): List<Track> {
        val body = JsonObject().apply {
            addProperty("search_text", query)
            addProperty("search_filter", "t")
            addProperty("full_page", false)
        }
        val request = Request.Builder().url("$api/api/bcsearch_public_api/1/autocomplete_elastic").post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return web.json(request).obj("auto").objects("results").filter { it.string("type") == "t" }.mapNotNull {
            Track(id, "${it.string("band_id") ?: return@mapNotNull null}-${it.string("id") ?: return@mapNotNull null}", it.string("name").orEmpty(),
                it.string("band_name").orEmpty(), it.string("album_name"), null, cover(it.string("art_id")), it.string("item_url_path"))
        }.take(limit)
    }

    override fun owns(link: HttpUrl): Boolean = link.host.endsWith(".bandcamp.com") && link.pathSegments.let { it.size >= 2 && it[0] == "track" && it[1].isNotEmpty() }

    override fun track(link: HttpUrl): Track {
        val page = web.text(get(link.newBuilder().scheme("https").query(null).fragment(null).build().toString()))
        val album = Regex("data-tralbum=\"([^\"]*)\"").find(page)?.let { web.parse(unescapeHtml(it.groupValues[1])) } ?: web.fail(Reason.UNREADABLE, "no song on the page")
        val about = album.obj("current")
        val song = album.objects("trackinfo").firstOrNull() ?: web.fail(Reason.UNREADABLE, "no song on the page")
        val id = "${about.string("band_id")}-${album.string("id")}"
        // the page also has the link, which works for a day
        song.obj("file").string("mp3-128")?.let { heard.put(id, AudioStream(it, Codec.MP3, 128, Delivery.FILE, expiry(it, "ts"))) }
        return Track(this.id, id, song.string("title").orEmpty(), album.string("artist").orEmpty(), null, length(song), cover(album.string("art_id")), link.toString())
    }

    /** The song with its length. */
    public fun details(id: String): Track {
        val answer = ask(id)
        link(answer)?.let { heard.put(id, it) }
        val song = answer.objects("tracks").firstOrNull() ?: web.fail(Reason.UNREADABLE, "no song in the answer")
        return Track(this.id, id, song.string("title") ?: answer.string("title").orEmpty(), answer.string("tralbum_artist") ?: answer.obj("band").string("name").orEmpty(),
            answer.string("album_title"), length(song), cover(answer.string("art_id")), answer.string("bandcamp_url"))
    }

    override fun streams(id: String): Streams {
        heard.get(id)?.let { return Streams(listOf(it)) }
        return Streams(listOf(link(ask(id)) ?: web.fail(Reason.NO_AUDIO, "not given out to listen to")))
    }

    override fun refused(id: String) { heard.remove(id) }

    private fun link(answer: JsonObject): AudioStream? =
        answer.objects("tracks").firstOrNull().obj("streaming_url").string("mp3-128")?.let { AudioStream(it, Codec.MP3, 128) }

    private fun length(song: JsonObject) = song.number("duration")?.toInt()?.takeIf { it > 0 }

    private fun ask(id: String): JsonObject {
        val (artist, song) = Regex("(\\d+)-(\\d+)").matchEntire(id)?.destructured ?: web.fail(Reason.GONE, "not a song id")
        val answer = web.json(get("$api/api/mobile/25/tralbum_details?band_id=$artist&tralbum_id=$song&tralbum_type=t"))
        if (answer.flag("error") == true) web.fail(Reason.GONE, answer.string("error_message") ?: "nothing there")
        return answer
    }

    private fun cover(art: String?) = art?.let { "https://f4.bcbits.com/img/a${it.padStart(10, '0')}_10.jpg" }
}
