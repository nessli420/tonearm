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
    private var player = playing()
    private val bodies = mutableListOf<String>()
    private val site = Site { request ->
        val body = request.body.readUtf8()
        when (request.requestUrl!!.encodedPath) {
            "/youtubei/v1/visitor_id" -> """{"responseContext":{"visitorData":"visitor${++visitors}"}}"""
            "/youtubei/v1/player" -> { bodies += body; if (silent.any { it in body }) 400 else player }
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

    @Test fun aVisitorWithoutAnAnswerIsReplacedOnce() {
        silent = setOf("visitor1")
        youtube.streams(ID)
        assertEquals(2, visitors)
        silent = setOf("visitor")
        refusedWith(Reason.REFUSED) { youtube.streams("bbbbbbbbbbb") }
        assertEquals(3, visitors)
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
            status("UNPLAYABLE", "No", ""","videoDetails":{"videoId":"$ID","isLive":true}""") to Reason.LIVE,
            status("OK", "", ""","videoDetails":{"videoId":"bbbbbbbbbbb"}""") to Reason.REFUSED,
            status("OK", "", ""","videoDetails":{"videoId":"$ID"}""") to Reason.NO_AUDIO,
        ).forEach { (answer, reason) -> player = answer; refusedWith(reason) { youtube.streams(ID) }; youtube.refused(ID) }
        refusedWith(Reason.GONE) { youtube.streams("../etc") }
    }

    @Test fun songsAndVideosAreFound() {
        assertEquals(listOf(Track(SourceId.YOUTUBE, ID, "Around", "One & Two", "Homework", 430, "https://img/a=w544-h544-l90", "${site.url}/watch?v=$ID"),
            Track(SourceId.YOUTUBE, "bbbbbbbbbbb", "Single", "Three", null, 61, null, "${site.url}/watch?v=bbbbbbbbbbb")), youtube.search("around"))
        val video = youtube.videos("around").single()
        assertEquals(listOf(ID, "A Video", "Channel", 3723), listOf(video.id, video.title, video.artist, video.durationSec))
    }

    @Test fun addressesOfVideosAreKnown() {
        listOf("https://www.youtube.com/watch?v=$ID&t=3", "https://music.youtube.com/watch?v=$ID", "https://youtu.be/$ID?si=x", "https://m.youtube.com/shorts/$ID")
            .forEach { assertTrue(it, youtube.owns(it.toHttpUrl())) }
        listOf("https://www.youtube.com/playlist?list=PL1", "https://www.youtube.com/watch?v=short", "https://notyoutube.com/watch?v=$ID", "https://youtu.be/")
            .forEach { assertFalse(it, youtube.owns(it.toHttpUrl())) }
    }

    private companion object {
        const val ID = "aaaaaaaaaaa"
        fun playing() = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID","title":"A Title","author":"Somebody - Topic","lengthSeconds":"212"},"streamingData":{"adaptiveFormats":[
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
        const val VIDEOS = """{"contents":[{"videoRenderer":{"videoId":"$ID","title":{"runs":[{"text":"A Video"}]},"ownerText":{"runs":[{"text":"Channel"}]},"lengthText":{"simpleText":"1:02:03"}}},
            {"videoRenderer":{"videoId":"bbbbbbbbbbb","title":{"runs":[{"text":"Live now"}]}}}]}"""
    }
}
