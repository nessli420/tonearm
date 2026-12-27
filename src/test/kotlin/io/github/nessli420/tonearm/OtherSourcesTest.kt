package io.github.nessli420.tonearm

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherSourcesTest {
    private val http = OkHttpClient()

    @Test fun bandcamp() = Site { request ->
        when (request.requestUrl!!.encodedPath) {
            "/api/bcsearch_public_api/1/autocomplete_elastic" -> """{"auto":{"results":[{"type":"t","id":2,"band_id":1,"name":"A Song","band_name":"Somebody","album_name":"Record","art_id":34,"item_url_path":"https://x.bandcamp.com/track/a"},{"type":"b","id":9}]}}"""
            "/api/mobile/25/tralbum_details" -> when (request.requestUrl!!.queryParameter("tralbum_id")) {
                "2" -> """{"title":"A Song","tralbum_artist":"Somebody","art_id":34,"tracks":[{"title":"A Song","duration":200.7,"streaming_url":{"mp3-128":"https://media/a"}}]}"""
                "3" -> """{"tracks":[{"title":"Hidden","streaming_url":null}]}"""
                else -> """{"error":true,"error_message":"No such tralbum"}"""
            }
            else -> null
        }
    }.use { site ->
        val bandcamp = Bandcamp(http, site.url)
        val song = bandcamp.search("a song").single()
        assertEquals(Track(SourceId.BANDCAMP, "1-2", "A Song", "Somebody", "Record", null, "https://f4.bcbits.com/img/a0000000034_10.jpg", "https://x.bandcamp.com/track/a"), song)
        assertEquals(200, bandcamp.details(song.id).durationSec)
        assertEquals(AudioStream("https://media/a", Codec.MP3, 128), bandcamp.streams(song.id).audio.single())
        refusedWith(Reason.NO_AUDIO) { bandcamp.streams("1-3") }
        refusedWith(Reason.GONE) { bandcamp.streams("1-4") }
        refusedWith(Reason.GONE) { bandcamp.streams("1") }
        assertEquals("the length and the link came in one answer", 1, site.asked.count { it.endsWith("tralbum_details") } - 2)
        assertTrue(bandcamp.owns("https://x.bandcamp.com/track/a".toHttpUrl()))
        assertFalse(bandcamp.owns("https://x.bandcamp.com/album/a".toHttpUrl()))
    }

    @Test fun aBandcampPageAlreadyHasTheLink() {
        val page = """{"id":2,"artist":"Somebody","art_id":34,"current":{"band_id":1},"trackinfo":[{"title":"Q & A","duration":61.0,"file":{"mp3-128":"https://media/a?ts=2000"}}]}""".replace("&", "&amp;").replace("\"", "&quot;")
        val asked = mutableListOf<String>()
        val pages = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.toString()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body("<script data-tralbum=\"$page\"></script>".toResponseBody()).build()
        }.build()
        val bandcamp = Bandcamp(pages)
        val song = bandcamp.track("https://x.bandcamp.com/track/a?from=x".toHttpUrl())
        assertEquals(listOf("1-2", "Q & A", "Somebody", 61), listOf(song.id, song.title, song.artist, song.durationSec))
        assertEquals(AudioStream("https://media/a?ts=2000", Codec.MP3, 128, Delivery.FILE, 2_000_000), bandcamp.streams(song.id).audio.single())
        assertEquals(listOf("https://x.bandcamp.com/track/a"), asked)
    }

    @Test fun audius() = Site { request ->
        fun song(id: String, more: String = "") = """{"id":"$id","title":"A Song","duration":226,"permalink":"/somebody/a-song","user":{"name":"Somebody"},"stream":{"url":"https://media/$id?s=1","mirrors":["https://copy","http://plain",null]}$more}"""
        when (request.requestUrl!!.encodedPath) {
            "/v1/tracks/search" -> """{"data":[${song("aa")},${song("bb", ""","access":{"stream":false}""")}]}"""
            "/v1/resolve" -> """{"data":${song("aa").replace("\"Somebody\"", "\"Somebody\",\"is_verified\":true")}}"""
            "/v1/tracks/aa" -> """{"data":${song("aa")}}"""
            "/v1/tracks/bb" -> """{"data":${song("bb", ""","access":{"stream":false}""")}}"""
            "/v1/tracks/cc" -> """{"data":${song("cc", ""","is_delete":true""")}}"""
            else -> null
        }
    }.use { site ->
        val audius = Audius(http, site.url.toHttpUrl())
        assertEquals(listOf(Track(SourceId.AUDIUS, "aa", "A Song", "Somebody", null, 226, null, "https://audius.co/somebody/a-song")), audius.search("a song"))
        assertEquals(listOf("https://media/aa?s=1", "https://copy/aa?s=1", "${site.url}/v1/tracks/aa/stream"), audius.streams("aa").audio.map { it.url })
        assertEquals("the search already brought the link", listOf("/v1/tracks/search"), site.asked)
        audius.refused("aa")
        audius.streams("aa")
        assertEquals("/v1/tracks/aa", site.asked.last())
        refusedWith(Reason.SIGN_IN) { audius.streams("bb") }
        refusedWith(Reason.GONE) { audius.streams("cc") }
        refusedWith(Reason.GONE) { audius.streams("dd") }
        val known = audius.track("https://audius.co/somebody/a-song".toHttpUrl())
        assertEquals("aa" to true, known.id to known.verified)
        assertFalse(audius.owns("https://audius.co/somebody/playlists".toHttpUrl()))
    }

    @Test fun freeMusicArchive() = Site { request ->
        if (!request.requestUrl!!.encodedPath.startsWith("/search") && "A_Song" !in request.path!!) null
        else listOf("A_Song" to "03:04", "Other" to "1:02:03").joinToString("") { (id, length) ->
            """<div data-track-info='{"handle":"$id","title":"Miri\u0027s &amp; Co","artistName":"Somebody","url":"https:\/\/freemusicarchive.org\/music\/S\/R\/$id\/"}'><a>12:34 in a title</a><span> $length </span></div>"""
        }
    }.use { site ->
        val archive = FreeMusicArchive(http, site.url.toHttpUrl())
        val songs = archive.search("a song")
        assertEquals(Track(SourceId.FREE_MUSIC_ARCHIVE, "A_Song", "Miri's & Co", "Somebody", null, 184, null, "https://freemusicarchive.org/music/S/R/A_Song/"), songs[0])
        assertEquals(3723, songs[1].durationSec)
        assertEquals("${site.url}/track/A_Song/stream/", archive.streams("A_Song").audio.single().url)
        refusedWith(Reason.GONE) { archive.streams("../x") }
        assertEquals("A_Song", archive.track("https://freemusicarchive.org/music/S/R/A_Song/".toHttpUrl()).id)
    }
}
