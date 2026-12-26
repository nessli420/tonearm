package io.github.nessli420.tonearm

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TonearmTest {
    private class Fake(override val id: SourceId, private val found: () -> List<Track>) : Source {
        override fun search(query: String, limit: Int) = found()
        override fun owns(link: HttpUrl) = link.host == id.name.lowercase()
        override fun track(link: HttpUrl) = Track(id, "1", "T", "A")
        override fun streams(id: String) = Streams(listOf(AudioStream("https://$id", Codec.MP3)))
    }

    @Test fun oneSourceFailingOrHangingLeavesTheOthers() {
        val song = Track(SourceId.AUDIUS, "1", "T", "A")
        val arm = Tonearm(OkHttpClient(), listOf(Fake(SourceId.YOUTUBE) { Thread.sleep(10_000); emptyList() },
            Fake(SourceId.SOUNDCLOUD) { throw LookupException(SourceId.SOUNDCLOUD, Reason.REFUSED, "no") }, Fake(SourceId.AUDIUS) { listOf(song) }))
        val started = System.nanoTime()
        val results = arm.search("t", timeoutMs = 2_000)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 8_000)
        assertEquals(mapOf(SourceId.AUDIUS to listOf(song)), results.tracks)
        assertEquals(setOf(SourceId.YOUTUBE, SourceId.SOUNDCLOUD), results.failures.keys)
        assertEquals(setOf(SourceId.AUDIUS), arm.search("t", from = setOf(SourceId.AUDIUS)).tracks.keys)
    }

    @Test fun anAddressGoesToTheSourceThatKnowsIt() {
        val arm = Tonearm(OkHttpClient(), listOf(Fake(SourceId.YOUTUBE) { emptyList() }, Fake(SourceId.AUDIUS) { emptyList() }))
        assertEquals(SourceId.AUDIUS, arm.track(" https://audius/x ")?.source)
        assertNull(arm.track("https://elsewhere/x"))
        assertNull(arm.track("not an address"))
    }

    @Test fun aLinkThatOnlyGivesItsFirstBytesDoesNotOpen() = Site { request ->
        when { request.path == "/half" && request.getHeader("Range") == "bytes=0-" -> 403; request.path == "/none" -> null; else -> "sound" }
    }.use { site ->
        val arm = Tonearm(OkHttpClient())
        assertTrue(arm.opens(AudioStream("${site.url}/whole", Codec.MP3)))
        assertFalse(arm.opens(AudioStream("${site.url}/half", Codec.MP3)))
        assertFalse(arm.opens(AudioStream("${site.url}/none", Codec.MP3)))
        site.close()
        assertFalse(arm.opens(AudioStream("${site.url}/whole", Codec.MP3)))
    }

    @Test fun aServerInTroubleIsAPlainFailure() = Site { 503 }.use { site ->
        val failure = org.junit.Assert.assertThrows(IOException::class.java) { Bandcamp(OkHttpClient(), site.url).streams("1-2") }
        assertFalse(failure is LookupException)
    }
}
