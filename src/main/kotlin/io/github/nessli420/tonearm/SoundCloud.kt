package io.github.nessli420.tonearm

import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * SoundCloud's web api, with the client id its page gives every visitor. A search already tells where each song's streams are,
 * so a song that was just found takes one more request. Songs that are only given out encrypted, or as a preview, are left alone.
 *
 * With an [account], the oauth token of someone who signed in, it asks as them and gets the songs their subscription plays in
 * full. The token is read for every request, goes to SoundCloud's api alone and is never kept; null asks as a guest.
 */
public class SoundCloud internal constructor(http: OkHttpClient, memory: Memory?, private val account: () -> String?, private val api: HttpUrl, private val site: String) : Source {
    @JvmOverloads public constructor(http: OkHttpClient, memory: Memory? = null, account: () -> String? = { null }) :
        this(http, memory, account, "https://api-v2.soundcloud.com".toHttpUrl(), "https://soundcloud.com")

    override val id: SourceId get() = SourceId.SOUNDCLOUD
    private val web = Web(http, id)
    private val songs = Recent<JsonObject>(15 * 60_000L)
    private val clientId = HandedOut("soundcloud_client", memory) {
        val page = web.text(get("$site/discover"))
        Regex(""""hydratable":"apiClient","data":\{"id":"(\w{20,40})"""").find(page)?.groupValues?.get(1) ?: web.fail(Reason.UNREADABLE, "no client id on the page")
    }

    override fun search(query: String, limit: Int): List<Track> =
        ask(api.newBuilder().addPathSegments("search/tracks").addQueryParameter("q", query).addQueryParameter("limit", limit.toString()).build())
            .objects("collection").mapNotNull(::read)

    override fun owns(link: HttpUrl): Boolean {
        val parts = link.pathSegments.filter { it.isNotEmpty() }
        return when (link.host) {
            "soundcloud.com", "www.soundcloud.com", "m.soundcloud.com" ->
                // someone's page has sections beside the songs, and a third part is only the key of a private song
                (parts.size == 2 || parts.size == 3 && parts[2].startsWith("s-")) && parts[0] !in SITE_PAGES && parts[1] !in PROFILE_PAGES
            else -> false
        }
    }

    override fun track(link: HttpUrl): Track {
        val plain = link.newBuilder().host("soundcloud.com").query(null).fragment(null).build()
        val found = ask(api.newBuilder().addPathSegment("resolve").addQueryParameter("url", plain.toString()).build())
        return read(found) ?: web.fail(Reason.GONE, "not the address of a song")
    }

    override fun streams(id: String): Streams {
        if (!SONG_ID.matches(id)) web.fail(Reason.GONE, "not a song id")
        val known = songs.get(kept(id)) ?: return open(look(id))
        return try { open(known) } catch (e: LookupException) {
            // what the search told can be too old by now
            if (e.reason != Reason.GONE && e.reason != Reason.REFUSED) throw e
            open(look(id))
        }
    }

    override fun refused(id: String) { songs.remove(kept(id)) }

    // a guest is told of a preview where a subscriber gets the song, so what one was told isn't for the other
    private fun kept(id: String) = "$id ${account()?.hashCode()}"

    private fun look(id: String): JsonObject =
        ask(api.newBuilder().addPathSegment("tracks").addPathSegment(id).build()).also { read(it) }

    private fun read(song: JsonObject): Track? {
        val id = song.string("id")?.takeIf { song.string("kind") == "track" && SONG_ID.matches(it) } ?: return null
        songs.put(kept(id), song)
        val about = song.obj("publisher_metadata")
        return Track(this.id, id, song.string("title").orEmpty(), about.string("artist") ?: song.obj("user").string("username").orEmpty(), about.string("album_title"),
            (song.number("full_duration") ?: song.number("duration"))?.let { (it / 1000).toInt() },
            (song.string("artwork_url") ?: song.obj("user").string("avatar_url"))?.replace("-large.", "-t500x500."), song.string("permalink_url"))
    }

    private fun open(song: JsonObject): Streams {
        val all = song.obj("media").objects("transcodings")
        val whole = all.filter { it.flag("snipped") != true }
        val offered = whole.filter { it.obj("format").string("protocol") in setOf("hls", "progressive") && kbps(it) != null }
            .sortedWith(compareByDescending<JsonObject> { kbps(it) }.thenByDescending { it.obj("format").string("protocol") == "progressive" })
        if (offered.isEmpty()) when {
            whole.any { "encrypted" in it.obj("format").string("protocol").orEmpty() } -> web.fail(Reason.PROTECTED, "only given out encrypted")
            song.string("policy") == "SNIP" || all.isNotEmpty() && whole.isEmpty() -> web.fail(Reason.PREVIEW, "only a preview")
            else -> web.fail(Reason.NO_AUDIO, "no stream for this song")
        }
        // each stream's link is a request of its own, so only the best one that is there is asked for
        var gone: LookupException? = null
        for (stream in offered) {
            val url = stream.string("url")?.toHttpUrlOrNull()?.takeIf { it.host == api.host && it.port == api.port } ?: continue
            try {
                val link = ask(url.newBuilder().apply { song.string("track_authorization")?.let { setQueryParameter("track_authorization", it) } }.build())
                    .string("url") ?: continue
                val format = stream.obj("format")
                return Streams(listOf(AudioStream(link, codec(stream), kbps(stream),
                    if (format.string("protocol") == "hls") Delivery.HLS else Delivery.FILE, expiry(link, "expires"))))
            } catch (e: LookupException) {
                if (e.reason != Reason.GONE) throw e
                gone = e
            }
        }
        throw gone ?: LookupException(id, Reason.UNREADABLE, "no link for any stream")
    }

    // "aac_160k", "mp3_1_0" and "opus_0_0"; the adaptive ones only name the others
    private fun kbps(stream: JsonObject): Int? = stream.string("preset").orEmpty().let {
        when {
            it.startsWith("aac_") -> it.removePrefix("aac_").substringBefore('k').toIntOrNull()
            it.startsWith("mp3_") -> 128
            it.startsWith("opus_") -> 64
            else -> null
        }
    }

    private fun codec(stream: JsonObject): Codec = when (stream.string("preset").orEmpty().substringBefore('_')) {
        "aac" -> Codec.AAC
        "mp3" -> Codec.MP3
        "opus" -> Codec.OPUS
        else -> Codec.OTHER
    }

    private fun ask(url: HttpUrl): JsonObject {
        val known = clientId.get()
        val first = web.answer(request(url, known))
        // an id that ran out is answered with 401
        return web.parse(web.checked(if (first.code == 401) web.answer(request(url, clientId.replace(known))) else first))
    }

    private fun request(url: HttpUrl, client: String) = Request.Builder().url(url.newBuilder().setQueryParameter("client_id", client).build())
        .header("Accept", "application/json").header("Origin", site).header("Referer", "$site/")
        .apply { account()?.ifBlank { null }?.let { header("Authorization", "OAuth $it") } }.build()

    private companion object {
        val SONG_ID = Regex("\\d{1,19}")
        val SITE_PAGES = setOf("discover", "stream", "search", "you", "charts", "upload", "pages", "settings", "messages", "tags", "jobs", "imprint")
        val PROFILE_PAGES = setOf("sets", "tracks", "albums", "reposts", "likes", "followers", "following", "popular-tracks", "comments")
    }
}
