package io.github.nessli420.tonearm

import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Asks the real sources and prints how long each step took: TONEARM_LIVE=1 ./gradlew test --tests '*LiveTest' */
class LiveTest {
    private val arm = Tonearm(OkHttpClient())
    private val searches = mapOf(SourceId.YOUTUBE to "daft punk around the world", SourceId.SOUNDCLOUD to "nocopyrightsounds",
        SourceId.BANDCAMP to "c418", SourceId.AUDIUS to "skrillex", SourceId.FREE_MUSIC_ARCHIVE to "kevin macleod")
    private val links = listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://soundcloud.com/forss/flickermood", "https://c418.bandcamp.com/track/sweden")

    @Test fun everySourceFindsSongsThatOpen() {
        assumeTrue(System.getenv("TONEARM_LIVE") != null)
        fun <T> timed(what: String, ask: () -> T): T? {
            val started = System.nanoTime()
            val answer = runCatching(ask)
            println("%-22s %5d ms  %s".format(what, (System.nanoTime() - started) / 1_000_000, answer.exceptionOrNull() ?: ""))
            return answer.getOrNull()
        }
        val silent = searches.filter { (id, query) ->
            println("\n$id")
            val found = timed("search") { arm.source(id)!!.search(query, 6) }.orEmpty()
            val opened = found.count { song ->
                println("  ${song.artist} | ${song.title} | ${song.album} | ${song.durationSec} s | ${song.link}")
                val best = timed("  streams") { arm.streams(song) }?.audio?.first()
                best != null && arm.opens(best).also { println("  ${best.codec} ${best.kbps} kbps ${best.delivery}, opens: $it") }
            }
            println("$opened of ${found.size} open")
            opened == 0
        }.keys
        val youtube = arm.source(SourceId.YOUTUBE) as YouTube
        println(timed("comments") { youtube.comments("dQw4w9WgXcQ", language = "de") }?.let { "${it.comments.size}, first ${it.comments.first()}, second page ${youtube.comments("dQw4w9WgXcQ", it.next)?.comments?.size}" })
        println("turned off: " + timed("comments") { youtube.comments("XqZsoesa55w") })
        println(timed("details") { youtube.details("Jb6gcoR266U") })
        println(timed("player number") { youtube.signatureTimestamp() })
        println(timed("videos") { youtube.videos("daft punk around the world official music video", 3) })
        links.forEach { link -> println(timed(link.substringAfter("//").take(22)) { arm.track(link) }) }
        println(timed("all at once") { arm.search("lofi", 5) }?.let { r -> r.tracks.mapValues { it.value.size }.toString() + r.failures })
        assertTrue("nothing plays from $silent", silent.isEmpty())
    }
}
