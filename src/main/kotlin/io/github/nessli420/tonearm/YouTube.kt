package io.github.nessli420.tonearm

import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Streams come from one request, made as an early YouTube app for Apple's headset: that one still gets plain links, which
 * need no script of the site to be run. It never gets live or restricted videos, and YouTube can stop answering it any day.
 */
public class YouTube internal constructor(http: OkHttpClient, memory: Memory?, private val api: String, private val music: String, private val site: String) : Source {
    @JvmOverloads public constructor(http: OkHttpClient, memory: Memory? = null) :
        this(http, memory, "https://youtubei.googleapis.com", "https://music.youtube.com", "https://www.youtube.com")

    override val id: SourceId get() = SourceId.YOUTUBE
    private val web = Web(http, id)
    private val players = Recent<JsonObject>(5 * 60_000L, 32)
    private val visitor = HandedOut("youtube_visitor", memory) {
        web.json(asHeadset("visitor_id", null, null)).obj("responseContext").string("visitorData") ?: web.fail(Reason.UNREADABLE, "no visitor id")
    }

    /** Songs from YouTube Music. [videos] also finds what was only uploaded as a video. */
    override fun search(query: String, limit: Int): List<Track> {
        val answer = web.json(asSite(music, "WEB_REMIX", "1.20261201.01.00", query, "EgWKAQIIAWoKEAkQBRAKEAMQBA=="))
        return answer.named("musicResponsiveListItemRenderer").mapNotNull(::song).distinctBy { it.id }.take(limit).toList()
    }

    public fun videos(query: String, limit: Int = 20): List<Track> {
        val answer = web.json(asSite(site, "WEB", "2.20261201.01.00", query, "EgIQAQ=="))
        return answer.named("videoRenderer").mapNotNull { video ->
            val id = video.string("videoId")?.takeIf(VIDEO_ID::matches) ?: return@mapNotNull null
            // a stream that is live has no length
            val length = video.obj("lengthText").string("simpleText")?.let(::seconds) ?: return@mapNotNull null
            Track(this.id, id, text(video.obj("title")), text(video.obj("ownerText")), null, length, cover(id), watch(id))
        }.distinctBy { it.id }.take(limit).toList()
    }

    override fun owns(link: HttpUrl): Boolean = videoId(link) != null

    override fun track(link: HttpUrl): Track {
        val id = videoId(link) ?: web.fail(Reason.GONE, "not the address of a video")
        val player = player(id)
        val details = player.obj("videoDetails") ?: refusal(player)
        return Track(this.id, id, details.string("title").orEmpty(), details.string("author").orEmpty().removeSuffix(" - Topic"),
            null, details.number("lengthSeconds")?.toInt()?.takeIf { it > 0 }, cover(id), watch(id))
    }

    override fun streams(id: String): Streams {
        val player = player(id)
        if (player.obj("playabilityStatus").string("status") != "OK") refusal(player)
        if (player.obj("videoDetails").flag("isLive") == true) web.fail(Reason.LIVE, "live right now")
        val formats = player.obj("streamingData").objects("adaptiveFormats").filter(::plain)
        val audio = formats.filter { it.string("mimeType").orEmpty().startsWith("audio/") }
            // the original before dubs of it, and of two that sound alike the one that takes less data
            .sortedWith(compareBy<JsonObject> { it.obj("audioTrack").flag("audioIsDefault") == false }
                .thenByDescending { QUALITIES.indexOf(it.string("audioQuality")) }.thenByDescending { codec(it) == Codec.OPUS }.thenByDescending(::kbps))
            .map { AudioStream(it.string("url")!!, codec(it), kbps(it), Delivery.FILE, expiry(it.string("url")!!, "expire")) }
        if (audio.isEmpty()) web.fail(Reason.NO_AUDIO, "no plain audio link")
        val video = formats.filter { it.string("mimeType").orEmpty().startsWith("video/") }
            .map { VideoStream(it.string("url")!!, it.string("mimeType")!!, int(it, "height"), int(it, "fps"), kbps(it), expiry(it.string("url")!!, "expire")) }
            .sortedWith(compareByDescending<VideoStream> { it.height }.thenByDescending { it.fps })
        return Streams(audio, video)
    }

    /** Links are tied to the visitor who asked for them, and some visitors only get links that don't play. */
    override fun refused(id: String) {
        players.remove(id)?.string(ASKED_AS)?.let(visitor::drop)
    }

    private fun player(videoId: String): JsonObject {
        if (!VIDEO_ID.matches(videoId)) web.fail(Reason.GONE, "not a video id")
        players.get(videoId)?.let { return it }
        val known = visitor.get()
        // some visitors never get an answer, so one that doesn't is replaced once
        val (asked, answer) = ask(videoId, known)?.let { known to it } ?: visitor.replace(known).let { it to (ask(videoId, it) ?: web.fail(Reason.REFUSED, "no answer")) }
        val shown = answer.obj("videoDetails").string("videoId")
        // a client that youtube turned away gets another video, which says so
        if (shown != null && shown != videoId) web.fail(Reason.REFUSED, "answered with another video")
        answer.addProperty(ASKED_AS, asked)
        if (answer.obj("playabilityStatus").string("status") == "OK") players.put(videoId, answer)
        return answer
    }

    private fun ask(videoId: String, visitor: String): JsonObject? {
        val answer = web.answer(asHeadset("player", visitor, videoId))
        if (answer.code == 400) return null
        return web.parse(web.checked(answer)).takeIf { it.has("playabilityStatus") }
    }

    private fun refusal(player: JsonObject): Nothing {
        val status = player.obj("playabilityStatus")
        val why = status.string("reason") ?: status.string("status") ?: "not playable"
        when {
            player.obj("videoDetails").flag("isLive") == true -> web.fail(Reason.LIVE, why)
            status.string("status") == "ERROR" -> web.fail(Reason.GONE, why)
            status.string("status") == "LOGIN_REQUIRED" -> web.fail(if ("bot" in why) Reason.REFUSED else Reason.SIGN_IN, why)
            else -> web.fail(Reason.NO_AUDIO, why)
        }
    }

    private fun plain(format: JsonObject): Boolean {
        val url = format.string("url")?.toHttpUrlOrNull() ?: return false
        // a link with an n has to be solved with the site's script first, and a segmented one isn't a file
        return url.isHttps && url.queryParameter("n") == null && format.string("type") != "FORMAT_STREAM_TYPE_OTF" && format.flag("isDrc") != true
    }

    private fun codec(format: JsonObject): Codec = format.string("mimeType").orEmpty().let {
        when {
            "opus" in it -> Codec.OPUS
            "mp4a" in it -> Codec.AAC
            else -> Codec.OTHER
        }
    }

    private fun kbps(format: JsonObject): Int = ((format.number("averageBitrate") ?: format.number("bitrate") ?: 0.0) / 1000).toInt()
    private fun int(format: JsonObject, key: String): Int = format.number(key)?.toInt() ?: 0

    private fun song(row: JsonObject): Track? {
        val id = row.obj("playlistItemData").string("videoId")?.takeIf(VIDEO_ID::matches) ?: return null
        val columns = row.objects("flexColumns").map { it.obj("musicResponsiveListItemFlexColumnRenderer").obj("text") }
        // "artists • album • length", where the album can be missing
        val about = text(columns.getOrNull(1)).split(" • ").map { it.trim() }
        val length = about.lastOrNull()?.let(::seconds)
        val facts = if (length != null) about.dropLast(1) else about
        val cover = row.named("musicThumbnailRenderer").firstOrNull().obj("thumbnail").objects("thumbnails").lastOrNull().string("url")
        return Track(this.id, id, text(columns.firstOrNull()), facts.firstOrNull().orEmpty(), facts.getOrNull(1), length,
            cover?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544"), "$music/watch?v=$id")
    }

    private fun text(value: JsonObject?): String = value.string("simpleText") ?: value.objects("runs").joinToString("") { it.get("text")?.asString.orEmpty() }.trim()
    private fun cover(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    private fun watch(id: String) = "$site/watch?v=$id"

    private fun videoId(link: HttpUrl): String? {
        val parts = link.pathSegments
        return when (link.host.removePrefix("www.").removePrefix("m.")) {
            "youtu.be" -> parts.firstOrNull()
            "youtube.com", "music.youtube.com" -> if (parts.firstOrNull() in setOf("shorts", "embed", "live")) parts.getOrNull(1) else link.queryParameter("v")
            else -> null
        }?.takeIf(VIDEO_ID::matches)
    }

    private fun asSite(host: String, name: String, version: String, query: String, filter: String): Request {
        val client = json("clientName" to name, "clientVersion" to version, "hl" to "en", "gl" to "US")
        val body = json("query" to query, "params" to filter).apply { add("context", JsonObject().apply { add("client", client) }) }
        return Request.Builder().url("$host/youtubei/v1/search?prettyPrint=false").header("Origin", host).post(body.toString().toRequestBody(JSON)).build()
    }

    private fun asHeadset(endpoint: String, visitor: String?, videoId: String?): Request {
        val client = json("clientName" to "VISIONOS", "clientVersion" to HEADSET, "deviceMake" to "Apple", "deviceModel" to "RealityDevice14,1",
            "osName" to "VISION_OS", "osVersion" to "1.3", "platform" to "MOBILE", "hl" to "en", "gl" to "US")
        visitor?.let { client.addProperty("visitorData", it) }
        val body = JsonObject().apply { add("context", JsonObject().apply { add("client", client) }) }
        videoId?.let {
            body.addProperty("videoId", it)
            body.addProperty("contentCheckOk", true)
            body.addProperty("racyCheckOk", true)
        }
        return Request.Builder().url("$api/youtubei/v1/$endpoint?prettyPrint=false").header("User-Agent", SAFARI)
            .header("X-YouTube-Client-Name", "101").header("X-YouTube-Client-Version", HEADSET).post(body.toString().toRequestBody(JSON)).build()
    }

    private fun json(vararg fields: Pair<String, String>) = JsonObject().apply { fields.forEach { (key, value) -> addProperty(key, value) } }

    private companion object {
        const val HEADSET = "0.1"
        const val SAFARI = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"
        const val ASKED_AS = "tonearm_visitor"
        val JSON = "application/json".toMediaType()
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        val QUALITIES = listOf("AUDIO_QUALITY_ULTRALOW", "AUDIO_QUALITY_LOW", "AUDIO_QUALITY_MEDIUM", "AUDIO_QUALITY_HIGH")
    }
}
