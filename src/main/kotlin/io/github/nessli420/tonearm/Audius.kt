package io.github.nessli420.tonearm

import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Audius' public api: mp3 at 320 kbps. A search already brings the link of each song's file, so playing one of them asks nothing more. */
public class Audius internal constructor(http: OkHttpClient, private val api: HttpUrl) : Source {
    public constructor(http: OkHttpClient) : this(http, "https://api.audius.co".toHttpUrl())

    override val id: SourceId get() = SourceId.AUDIUS
    private val web = Web(http, id)
    private val songs = Recent<JsonObject>(5 * 60_000L)

    override fun search(query: String, limit: Int): List<Track> =
        web.json(get(at("tracks/search").addQueryParameter("query", query).addQueryParameter("limit", limit.toString()).build().toString()))
            .objects("data").filter { refusal(it) == null }.mapNotNull(::read).take(limit)

    override fun owns(link: HttpUrl): Boolean =
        link.host.removePrefix("www.") == "audius.co" && link.pathSegments.filter { it.isNotEmpty() }.let { it.size == 2 && it[1] !in PROFILE_PAGES }

    override fun track(link: HttpUrl): Track {
        val plain = "https://audius.co" + link.encodedPath
        return read(web.json(get(at("resolve").addQueryParameter("url", plain).build().toString())).obj("data")) ?: web.fail(Reason.GONE, "not the address of a song")
    }

    override fun streams(id: String): Streams {
        if (!SONG_ID.matches(id)) web.fail(Reason.GONE, "not a song id")
        val song = songs.get(id) ?: web.json(get(at("tracks/$id").build().toString())).obj("data") ?: web.fail(Reason.UNREADABLE, "no song in the answer")
        refusal(song)?.let { (reason, why) -> web.fail(reason, why) }
        // servers drop out now and then, so the ones that have a copy come next, and last the address that looks one up at the time of playing
        val file = song.obj("stream").string("url")?.toHttpUrlOrNull()
        val copies = song.obj("stream").array("mirrors").mapNotNull { mirror ->
            val server = mirror.takeIf { it.isJsonPrimitive }?.asString?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return@mapNotNull null
            file?.newBuilder()?.scheme("https")?.host(server.host)?.port(server.port)?.build()
        }
        val links = (listOfNotNull(file) + copies + at("tracks/$id/stream").build()).distinct()
        return Streams(links.map { AudioStream(it.toString(), Codec.MP3, 320) })
    }

    override fun refused(id: String) { songs.remove(id) }

    private fun refusal(song: JsonObject): Pair<Reason, String>? = when {
        song.flag("is_delete") == true || song.flag("is_available") == false -> Reason.GONE to "taken down"
        song.obj("access").flag("stream") == false -> Reason.SIGN_IN to "only for the artist's supporters"
        song.flag("is_streamable") == false -> Reason.NO_AUDIO to "not given out to listen to"
        else -> null
    }

    private fun read(song: JsonObject?): Track? = song.string("id")?.takeIf { song.obj("user") != null && song.string("title") != null }?.let {
        songs.put(it, song!!)
        Track(id, it, song.string("title").orEmpty(), song.obj("user").string("name").orEmpty(), null, song.number("duration")?.toInt(),
            song.obj("artwork").string("480x480"), song.string("permalink")?.let { path -> "https://audius.co$path" },
            verified = song.obj("user").flag("is_verified") == true)
    }

    private fun at(path: String) = api.newBuilder().addPathSegment("v1").addPathSegments(path)

    private companion object {
        val SONG_ID = Regex("[A-Za-z0-9]{1,20}")
        val PROFILE_PAGES = setOf("albums", "playlists", "reposts", "collectibles")
    }
}
