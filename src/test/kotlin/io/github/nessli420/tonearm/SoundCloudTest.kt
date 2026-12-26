package io.github.nessli420.tonearm

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundCloudTest {
    private var valid = "a".repeat(32)
    private var media = listOf("aac_96k/hls", "aac_160k/hls", "abr_sq/hls")
    private var policy = "ALLOW"
    private var stale = false
    private var token: String? = null
    private val site = Site { request ->
        val url = request.requestUrl!!
        val policy = if (request.getHeader("Authorization") == "OAuth subscriber") "ALLOW" else policy
        fun song() = """{"kind":"track","id":7,"title":"A Song","duration":30000,"full_duration":212900,"policy":"$policy","track_authorization":"${if (stale) "old" else "auth"}",
            "permalink_url":"https://soundcloud.com/someone/a-song","artwork_url":"https://img/x-large.jpg","user":{"username":"uploader"},"publisher_metadata":{"artist":"Somebody"},
            "media":{"transcodings":[${media.joinToString(",") { val (preset, protocol) = it.split('/')
                """{"url":"${this.url}/media/$preset","preset":"$preset","snipped":${policy == "SNIP"},"format":{"protocol":"$protocol"}}""" }}]}}"""
        when {
            url.encodedPath == "/discover" -> """<script>[{"hydratable":"apiClient","data":{"id":"$valid","isExpiring":false}}]</script>"""
            url.queryParameter("client_id") != valid -> 401
            url.encodedPath == "/search/tracks" -> """{"collection":[${song()},{"kind":"playlist","id":8}]}"""
            url.encodedPath == "/tracks/7" -> { stale = false; song() }
            url.encodedPath == "/resolve" -> if (url.queryParameter("url")!!.endsWith("/someone/a-song")) song() else """{"kind":"user","id":1}"""
            url.encodedPath.startsWith("/media/") -> if (url.queryParameter("track_authorization") != "auth") 403 else if ("gone" in url.encodedPath) null
                else """{"url":"https://media/${url.pathSegments.last()}?expires=2000"}"""
            else -> null
        }
    }
    private val notes = Notes()
    private val soundcloud = SoundCloud(OkHttpClient(), notes, { token }, site.url.toHttpUrl(), site.url)
    @After fun close() = site.close()

    @Test fun aFoundSongTakesOneMoreRequestForItsBestStream() {
        assertEquals(listOf(Track(SourceId.SOUNDCLOUD, "7", "A Song", "Somebody", null, 212, "https://img/x-t500x500.jpg", "https://soundcloud.com/someone/a-song")), soundcloud.search("a song"))
        assertEquals(listOf(AudioStream("https://media/aac_160k?expires=2000", Codec.AAC, 160, Delivery.HLS, 2_000_000)), soundcloud.streams("7").audio)
        assertEquals(listOf("/discover", "/search/tracks", "/media/aac_160k"), site.asked)
    }

    @Test fun aSongKnownOnlyByIdIsLookedUpFirst() {
        soundcloud.streams("7")
        assertEquals(listOf("/discover", "/tracks/7", "/media/aac_160k"), site.asked)
    }

    @Test fun whatTheSearchToldCanBeTooOld() {
        stale = true
        soundcloud.search("a song")
        assertEquals("https://media/aac_160k?expires=2000", soundcloud.streams("7").audio.single().url)
        assertEquals(listOf("/media/aac_160k", "/tracks/7", "/media/aac_160k"), site.asked.takeLast(3))
    }

    @Test fun aClientIdIsKeptAndReplacedWhenItRunsOut() {
        notes.kept["soundcloud_client"] = valid
        soundcloud.search("a song")
        assertEquals(listOf("/search/tracks"), site.asked)
        valid = "b".repeat(32)
        soundcloud.search("a song")
        assertEquals(listOf("/search/tracks", "/discover", "/search/tracks"), site.asked.drop(1))
        assertEquals(valid, notes.kept["soundcloud_client"])
    }

    @Test fun aMissingStreamGivesWayToTheNext() {
        media = listOf("aac_96k/hls", "aac_160kgone/hls", "mp3_1_0/progressive")
        assertEquals(listOf(Codec.MP3, Delivery.FILE), soundcloud.streams("7").audio.single().let { listOf(it.codec, it.delivery) })
    }

    @Test fun encryptedSongsAndPreviewsAreLeftAlone() {
        media = listOf("aac_160k/cbc-encrypted-hls", "aac_160k/ctr-encrypted-hls")
        refusedWith(Reason.PROTECTED) { soundcloud.streams("7") }
        media = emptyList()
        soundcloud.refused("7")
        refusedWith(Reason.NO_AUDIO) { soundcloud.streams("7") }
        media = listOf("mp3_1_0/progressive"); policy = "SNIP"
        soundcloud.refused("7")
        refusedWith(Reason.PREVIEW) { soundcloud.streams("7") }
        assertFalse("no stream was asked for", site.asked.any { it.startsWith("/media") })
        refusedWith(Reason.GONE) { soundcloud.streams("9") }
    }

    @Test fun aSubscriberGetsWhatAGuestOnlyHearsAPreviewOf() {
        policy = "SNIP"
        soundcloud.search("a song")
        refusedWith(Reason.PREVIEW) { soundcloud.streams("7") }
        token = "subscriber"
        assertEquals("https://media/aac_160k?expires=2000", soundcloud.streams("7").audio.single().url)
        token = "someone without a subscription"
        refusedWith(Reason.PREVIEW) { soundcloud.streams("7") }
        assertFalse("the token isn't kept", notes.kept.values.any { "subscri" in it })
    }

    @Test fun addressesOfSongsAreKnown() {
        assertEquals("7", soundcloud.track("https://m.soundcloud.com/someone/a-song?in=x".toHttpUrl()).id)
        refusedWith(Reason.GONE) { soundcloud.track("https://soundcloud.com/someone/else".toHttpUrl()) }
        assertTrue(soundcloud.owns("https://soundcloud.com/someone/a-song/s-Abc12".toHttpUrl()))
        listOf("https://soundcloud.com/someone", "https://soundcloud.com/someone/sets/x", "https://soundcloud.com/someone/likes", "https://soundcloud.com/discover/x", "https://example.com/a/b")
            .forEach { assertFalse(it, soundcloud.owns(it.toHttpUrl())) }
    }
}
