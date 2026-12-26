package io.github.nessli420.tonearm

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows

/** Stands in for a source: [answer] gets every request, and [asked] keeps their paths. */
internal class Site(private val answer: Site.(RecordedRequest) -> Any?) : AutoCloseable {
    private val server = MockWebServer()
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())
    val url: String

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.requestUrl!!.encodedPath
                return when (val it = answer(request)) {
                    null -> MockResponse().setResponseCode(404).setBody("{}")
                    is Int -> MockResponse().setResponseCode(it)
                    else -> MockResponse().setBody(it.toString())
                }
            }
        }
        server.start()
        url = server.url("/").toString().trimEnd('/')
    }

    override fun close() = server.shutdown()
}

internal fun refusedWith(reason: Reason, call: () -> Unit) = assertEquals(reason, assertThrows(LookupException::class.java) { call() }.reason)

internal class Notes : Memory {
    val kept = HashMap<String, String>()
    override fun read(key: String): String? = kept[key]
    override fun write(key: String, value: String) { kept[key] = value }
}
