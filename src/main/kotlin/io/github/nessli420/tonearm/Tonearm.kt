package io.github.nessli420.tonearm

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What each source found, in the order the sources were given, and why the others found nothing. */
public class Results(public val tracks: Map<SourceId, List<Track>>, public val failures: Map<SourceId, IOException>)

/** All sources behind one door. Every call blocks on the network and can be made from any thread. */
public class Tonearm(private val http: OkHttpClient, public val sources: List<Source>) {
    @JvmOverloads public constructor(http: OkHttpClient = OkHttpClient(), memory: Memory? = null) :
        this(http, listOf(YouTube(http, memory), SoundCloud(http, memory), Bandcamp(http), Audius(http), FreeMusicArchive(http)))

    private val threads = Executors.newCachedThreadPool { Thread(it, "tonearm").apply { isDaemon = true } }

    public fun source(id: SourceId): Source? = sources.firstOrNull { it.id == id }

    /** Asks the sources at the same time and waits at most [timeoutMs] for all of them, so a slow one doesn't hold up the others. */
    @JvmOverloads
    public fun search(query: String, limit: Int = 20, from: Set<SourceId> = SourceId.entries.toSet(), timeoutMs: Long = 6_000): Results {
        val asked = sources.filter { it.id in from }
        val answers = threads.invokeAll(asked.map { Callable { it.search(query, limit) } }, timeoutMs, TimeUnit.MILLISECONDS)
        val tracks = LinkedHashMap<SourceId, List<Track>>()
        val failures = LinkedHashMap<SourceId, IOException>()
        asked.zip(answers).forEach { (source, answer) ->
            try { tracks[source.id] = answer.get() }
            catch (_: CancellationException) { failures[source.id] = IOException("${source.id} took longer than $timeoutMs ms") }
            catch (e: ExecutionException) { failures[source.id] = e.cause as? IOException ?: throw e }
        }
        return Results(tracks, failures)
    }

    /** The song at an address, or null when no source knows addresses like it. */
    public fun track(link: String): Track? = link.trim().toHttpUrlOrNull()?.let { url -> sources.firstOrNull { it.owns(url) }?.track(url) }

    public fun streams(track: Track): Streams = streams(track.source, track.id)

    public fun streams(source: SourceId, id: String): Streams =
        requireNotNull(source(source)) { "$source is not one of the sources" }.streams(id)

    /** A link of this song was turned away while playing; the next lookup starts afresh. */
    public fun refused(source: SourceId, id: String) { source(source)?.refused(id) }

    /** Whether a player would get this stream. It asks for the whole of it and reads nothing, as some links only allow their first bytes. */
    public fun opens(stream: AudioStream): Boolean {
        val request = Request.Builder().url(stream.url).header("User-Agent", Web.BROWSER)
        if (stream.delivery == Delivery.FILE) request.header("Range", "bytes=0-")
        return try { http.newCall(request.build()).execute().use { it.isSuccessful } } catch (_: IOException) { false }
    }
}
