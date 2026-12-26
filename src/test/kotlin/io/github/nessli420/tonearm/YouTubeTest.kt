package io.github.nessli420.tonearm

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTest {
    private var visitors = 0
    private var silent = setOf<String>()
    private var distrusted: Pair<String, String>? = null
    private var player = playing()
    private var comments = ""
    private var script = "e03ac44d"
    private val bodies = mutableListOf<String>()
    private val site = Site { request ->
        val body = request.body.readUtf8()
        when (request.requestUrl!!.encodedPath) {
            "/youtubei/v1/visitor_id" -> """{"responseContext":{"visitorData":"visitor${++visitors}"}}"""
            "/youtubei/v1/next" -> { bodies += body; comments }
            "/iframe_api" -> """var u = "https:\/\/www.youtube.com\/s\/player\/${script}\/www-widgetapi";"""
            "/s/player/$script/player_es6.vflset/en_US/base.js" -> "x".repeat(100_000) + ",signatureTimestamp:20802," + "y".repeat(3_000_000)
            "/youtubei/v1/player" -> if ("\"WEB\"" in body) ABOUT else { bodies += body; if (silent.any { it in body }) 400 else distrusted?.takeIf { it.first in body }?.second ?: player }
            "/youtubei/v1/search" -> if ("WEB_REMIX" in body) SONGS else VIDEOS
            else -> null
        }
    }
    private val notes = Notes()
    private val youtube = YouTube(OkHttpClient(), notes, site.url, site.url, site.url)
    @After fun close() = site.close()

    @Test fun plainStreamsComeBestFirst() {
        val streams = youtube.streams(ID)
        assertEquals(listOf("opus", "aac", "small", "dub"), streams.audio.map { it.url.toHttpUrl().host })
        assertEquals(AudioStream("https://opus/?expire=2000", Codec.OPUS, 133, Delivery.FILE, 2_000_000), streams.audio[0])
        assertEquals(listOf(1080, 360), streams.video.map { it.height })
    }

    @Test fun aSongAndItsStreamsTakeOneRequestAndTheVisitorIsKept() {
        val song = youtube.track("https://youtu.be/$ID".toHttpUrl())
        assertEquals(listOf("A Title", "Somebody", 212), listOf(song.title, song.artist, song.durationSec))
        youtube.streams(song.id)
        assertEquals(listOf("/youtubei/v1/visitor_id", "/youtubei/v1/player"), site.asked)
        YouTube(OkHttpClient(), notes, site.url, site.url, site.url).streams(ID)
        assertEquals("a new start uses the kept visitor", 1, visitors)
    }

    @Test fun aVisitorWithoutAnAnswerIsReplacedUntilThreeOthersGotNoneEither() {
        silent = setOf("visitor1", "visitor2")
        youtube.streams(ID)
        assertEquals(3, visitors)
        silent = setOf("visitor")
        refusedWith(Reason.REFUSED) { youtube.streams("bbbbbbbbbbb") }
        assertEquals(6, visitors)
    }

    @Test fun aVisitorTakenForABotIsReplacedToo() {
        distrusted = "visitor1" to """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
        youtube.streams(ID)
        distrusted = "visitor2" to playing("ccccccccccc")
        youtube.streams("bbbbbbbbbbb".also { player = playing(it) })
        assertEquals(3, visitors)
        youtube.streams("bbbbbbbbbbb")
        assertEquals("the one that is trusted stays", 3, visitors)
    }

    @Test fun aRefusedLinkIsLookedUpAgainAsSomeoneElse() {
        youtube.streams(ID)
        youtube.refused(ID)
        youtube.streams(ID)
        assertTrue("visitor2" in bodies.last())
    }

    @Test fun whatDoesNotPlaySaysWhy() {
        fun status(status: String, reason: String, details: String = "") = """{"playabilityStatus":{"status":"$status","reason":"$reason"}$details}"""
        mapOf(status("ERROR", "Video unavailable") to Reason.GONE, status("LOGIN_REQUIRED", "Sign in to confirm your age") to Reason.SIGN_IN,
            status("LOGIN_REQUIRED", "Sign in to confirm you're not a bot") to Reason.REFUSED, status("UNPLAYABLE", "No") to Reason.NO_AUDIO,
            status("OK", "", ""","videoDetails":{"videoId":"bbbbbbbbbbb"}""") to Reason.REFUSED,
            status("OK", "", ""","videoDetails":{"videoId":"$ID"}""") to Reason.NO_AUDIO,
        ).forEach { (answer, reason) -> player = answer; refusedWith(reason) { youtube.streams(ID) }; youtube.refused(ID) }
        refusedWith(Reason.GONE) { youtube.streams("../etc") }
    }

    @Test fun songsAndVideosAreFound() {
        assertEquals(listOf(Track(SourceId.YOUTUBE, ID, "Around", "One & Two", "Homework", 430, "https://img/a=w544-h544-l90", "${site.url}/watch?v=$ID"),
            Track(SourceId.YOUTUBE, "bbbbbbbbbbb", "Single", "Three", null, 61, null, "${site.url}/watch?v=bbbbbbbbbbb")), youtube.search("around"))
        val video = youtube.videos("around").single()
        assertEquals(listOf(ID, "A Video", "Channel", 3723, 144_912_272L), listOf(video.id, video.title, video.artist, video.durationSec, video.plays))
    }

    @Test fun aLiveStreamIsAPlaylistWithoutAnEnd() {
        player = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID","isLive":true},"streamingData":{"hlsManifestUrl":"https://live/","adaptiveFormats":[{"mimeType":"audio/mp4","url":"https://part/"}]}}"""
        assertEquals(Streams(listOf(AudioStream("https://live/", Codec.AAC, null, Delivery.HLS)), live = true), youtube.streams(ID))
    }

    @Test fun commentsComePageByPage() {
        fun comment(id: String, text: String, likes: String) = """{"commentEntityPayload":{"properties":{"commentId":"$id","content":{"content":"$text"},"publishedTime":"vor 2 Tagen"},
            "author":{"displayName":"@$id","avatarThumbnailUrl":"https://a/$id"},"toolbar":{$likes}}}"""
        fun row(token: String) = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}"""
        comments = """{"onResponseReceivedEndpoints":[{"reloadContinuationItemsCommand":{"continuationItems":[{"commentsHeaderRenderer":{}}]}},
            {"reloadContinuationItemsCommand":{"continuationItems":[{"commentThreadRenderer":{"replies":${row("replies")}}},${row("more")}]}}],
            "mutations":[${comment("a", "Hi & bye", "\"likeCountNotliked\":\"226.160\"")},${comment("b", "", "")},${comment("c", "Second", "")}]}"""
        val first = youtube.comments(ID, language = "de")!!
        assertEquals(listOf(Comment("a", "@a", "https://a/a", "Hi & bye", "vor 2 Tagen", 226_160), Comment("c", "@c", "https://a/c", "Second", "vor 2 Tagen", 0)), first.comments)
        assertEquals("more", first.next)
        assertTrue("\"hl\":\"de\"" in bodies.last())
        // what the site itself sends for this video
        youtube.comments("dQw4w9WgXcQ")
        assertTrue("Eg0SC2RRdzR3OVdnWGNRGAYyJSIRIgtkUXc0dzlXZ1hjUTAAeAJCEGNvbW1lbnRzLXNlY3Rpb24%3D" in com.google.gson.JsonParser.parseString(bodies.last()).string("continuation")!!)
        comments = comments.replace("reloadContinuationItemsCommand", "appendContinuationItemsAction").replace(",${row("more")}", "")
        assertEquals("the last page", null, youtube.comments(ID, "more")!!.next)
        comments = """{"responseContext":{}}"""
        assertEquals("turned off", null, youtube.comments(ID))
        assertEquals(Comments(emptyList(), null), youtube.comments(ID, "more"))
    }

    @Test fun theDescriptionAndDateAreTold() =
        assertEquals(Details("Provided to YouTube by X", "2009-10-24", "https://big"), youtube.details(ID))

    @Test fun thePlayersNumberIsReadOnce() {
        assertEquals(20802, youtube.signatureTimestamp())
        youtube.signatureTimestamp()
        val again = YouTube(OkHttpClient(), notes, site.url, site.url, site.url)
        assertEquals(20802, again.signatureTimestamp())
        assertEquals(listOf("/iframe_api", "/s/player/e03ac44d/player_es6.vflset/en_US/base.js", "/iframe_api"), site.asked)
    }

    @Test fun countsAreReadInManyLanguages() {
        mapOf("433K" to 433_000L, "1.2M" to 1_200_000L, "679" to 679L, "226.160" to 226_160L, "283\u00a0K" to 283_000L, "1,5\u00a0M" to 1_500_000L, "127\u00a0k" to 127_000L,
            "1.4\u00a0\u0932\u093e\u0916" to 140_000L, "71\u00a0\u0939\u091c\u093c\u093e\u0930" to 71_000L, "71\u00a0\u0939\u095b\u093e\u0930" to 71_000L, "295\u00a0rb" to 295_000L,
            "7.8\u4e07" to 78_000L, "14\ub9cc" to 140_000L, "140\u00a0tys." to 140_000L, "230\u00a0mil" to 230_000L, "231\u00a0\u0442\u044b\u0441." to 231_000L, "130\u00a0B" to 130_000L,
            "4.3\u00a0\u0644\u0627\u06a9\u06be" to 430_000L, "141\u00a0\u0623\u0644\u0641" to 141_000L, "3 things" to null, "" to null)
            .forEach { (shown, number) -> assertEquals(shown, number, count(shown)) }
    }

    @Test fun addressesOfVideosAreKnown() {
        listOf("https://www.youtube.com/watch?v=$ID&t=3", "https://music.youtube.com/watch?v=$ID", "https://youtu.be/$ID?si=x", "https://m.youtube.com/shorts/$ID")
            .forEach { assertTrue(it, youtube.owns(it.toHttpUrl())) }
        listOf("https://www.youtube.com/playlist?list=PL1", "https://www.youtube.com/watch?v=short", "https://notyoutube.com/watch?v=$ID", "https://youtu.be/")
            .forEach { assertFalse(it, youtube.owns(it.toHttpUrl())) }
    }

    private companion object {
        const val ID = "aaaaaaaaaaa"
        const val ABOUT = """{"playabilityStatus":{"status":"UNPLAYABLE"},"videoDetails":{"videoId":"$ID","shortDescription":"Provided to YouTube by X","thumbnail":{"thumbnails":[{"url":"https://small","height":90},{"url":"https://big","height":1080}]}},
            "microformat":{"playerMicroformatRenderer":{"publishDate":"2009-10-24T23:57:33-07:00"}}}"""
        fun playing(id: String = ID) = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$id","title":"A Title","author":"Somebody - Topic","lengthSeconds":"212"},"streamingData":{"adaptiveFormats":[
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":360,"fps":30,"bitrate":500000,"url":"https://v360/"},{"mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"fps":30,"url":"https://v1080/"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_LOW","averageBitrate":50000,"url":"https://small/"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_MEDIUM","averageBitrate":150000,"url":"https://dub/","audioTrack":{"audioIsDefault":false}},
            {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","audioQuality":"AUDIO_QUALITY_MEDIUM","averageBitrate":129000,"url":"https://aac/"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_MEDIUM","averageBitrate":133000,"url":"https://opus/?expire=2000"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_MEDIUM","url":"https://locked/?n=abc"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_MEDIUM","isDrc":true,"url":"https://drc/"},
            {"mimeType":"audio/webm; codecs=\"opus\"","signatureCipher":"s=1"}]}}"""

        fun row(id: String, title: String, about: String, cover: String = "") = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},$cover"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${about.split('|').joinToString(",") { """{"text":"$it"}""" }}]}}}]}}"""
        val SONGS = """{"contents":[${row(ID, "Around", "One| & |Two| • |Homework| • |7:10", """"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://img/a=w60-h60-l90"}]}}},""")},
            ${row("bbbbbbbbbbb", "Single", "Three| • |1:01")},${row(ID, "Again", "One| • |7:10")},{"musicResponsiveListItemRenderer":{}}]}"""
        const val VIDEOS = """{"contents":[{"videoRenderer":{"videoId":"$ID","title":{"runs":[{"text":"A Video"}]},"ownerText":{"runs":[{"text":"Channel"}]},"lengthText":{"simpleText":"1:02:03"},"viewCountText":{"simpleText":"144,912,272 views"}}},
            {"videoRenderer":{"videoId":"bbbbbbbbbbb","title":{"runs":[{"text":"Live now"}]}}}]}"""
    }
}
