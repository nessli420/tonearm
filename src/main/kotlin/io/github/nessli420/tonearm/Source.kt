package io.github.nessli420.tonearm

import okhttp3.HttpUrl

/**
 * One place songs come from. Every call blocks on the network and can be made from any thread.
 * They throw [LookupException] when the source has a reason not to answer, and another IOException when it can't be reached.
 */
public interface Source {
    public val id: SourceId

    /** Best match first; empty when nothing fits. */
    public fun search(query: String, limit: Int = 20): List<Track>

    /** Whether [link] is the address of a song here, going by how it looks. */
    public fun owns(link: HttpUrl): Boolean

    /** The song at an address that this source [owns]. */
    public fun track(link: HttpUrl): Track

    public fun streams(id: String): Streams

    /** A link of this song was turned away while playing, so the next lookup doesn't reuse what led to it. */
    public fun refused(id: String) {}
}
