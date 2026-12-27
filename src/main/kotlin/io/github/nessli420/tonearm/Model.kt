package io.github.nessli420.tonearm

import java.io.IOException

public enum class SourceId { YOUTUBE, SOUNDCLOUD, BANDCAMP, AUDIUS, FREE_MUSIC_ARCHIVE }

/** A song on one source. [id] is what [Source.streams] takes; fields a source doesn't tell are null.
 * [verified] is true when the source vouches that [artist] uploaded it, which only Audius does. */
public data class Track(
    val source: SourceId,
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSec: Int? = null,
    val artworkUrl: String? = null,
    val link: String? = null,
    val plays: Long? = null,
    val verified: Boolean = false,
)

public enum class Codec { AAC, OPUS, MP3, OTHER }

/** FILE is one file that takes range requests. HLS is a playlist, which the player has to support. */
public enum class Delivery { FILE, HLS }

/** [url] plays without cookies or extra headers until [expiresAt], in epoch milliseconds, or null when the source doesn't tell. */
public data class AudioStream(
    val url: String,
    val codec: Codec,
    val kbps: Int? = null,
    val delivery: Delivery = Delivery.FILE,
    val expiresAt: Long? = null,
)

/** Picture only; the sound is in [Streams.audio]. */
public data class VideoStream(val url: String, val mimeType: String, val height: Int, val fps: Int, val kbps: Int? = null, val expiresAt: Long? = null)

/** Both lists are best first, and [audio] is never empty. What is [live] has no end and can't be saved. */
public data class Streams(val audio: List<AudioStream>, val video: List<VideoStream> = emptyList(), val live: Boolean = false)

/** [age] is in the words of the language that was asked for, and [likes] is rounded the way the source shows it. */
public data class Comment(val id: String, val author: String, val avatarUrl: String?, val text: String, val age: String, val likes: Long?)

/** [next] gets the page after this one, null on the last. */
public data class Comments(val comments: List<Comment>, val next: String?)

/** What a page says about a song besides the song itself. [published] is a date such as 2009-10-24. */
public data class Details(val description: String, val published: String?, val artworkUrl: String?)

public enum class Reason {
    /** The song isn't there, or not anymore. */
    GONE,
    /** The song is only given out encrypted. */
    PROTECTED,
    /** Without a subscription there is only a short preview. */
    PREVIEW,
    /** The source wants an account for this one, such as for an age limit. */
    SIGN_IN,
    /** The song is there, but the source gives no audio for it here. */
    NO_AUDIO,
    /** The source turned the request itself away: too many requests, or a bot check. Asking again right away makes it worse. */
    REFUSED,
    /** The answer isn't what this version understands, so the source has probably changed. */
    UNREADABLE,
}

/** The source answered, but not with what was asked for. A connection that failed is a plain [IOException]. */
public class LookupException(public val source: SourceId, public val reason: Reason, message: String) : IOException("$source: $message")

/** Keeps the anonymous ids that YouTube and SoundCloud ask for, which saves their first lookup a request after a restart. */
public interface Memory {
    public fun read(key: String): String?
    public fun write(key: String, value: String)
}
