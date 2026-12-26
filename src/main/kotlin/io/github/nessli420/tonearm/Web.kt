package io.github.nessli420.tonearm

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

internal class Answer(val code: Int, val text: String)

internal class Web(http: OkHttpClient, private val source: SourceId) {
    // a caller that set its own limit keeps it
    private val http = if (http.callTimeoutMillis > 0) http else http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    fun answer(request: Request): Answer {
        val named = if (request.header("User-Agent") == null) request.newBuilder().header("User-Agent", BROWSER).build() else request
        return http.newCall(named).execute().use { Answer(it.code, it.body?.string().orEmpty()) }
    }

    fun text(request: Request): String = checked(answer(request))

    fun json(request: Request): JsonObject = parse(text(request))

    /** Looks for [what] in a long answer and stops reading where it stands. */
    fun find(request: Request, what: Regex, most: Long = 4L shl 20): MatchResult? {
        http.newCall(request.newBuilder().header("User-Agent", BROWSER).build()).execute().use { response ->
            if (!response.isSuccessful) checked(Answer(response.code, ""))
            val source = response.body?.source() ?: return null
            var size = 32L shl 10
            while (true) {
                val more = source.request(size)
                what.find(source.buffer.snapshot().utf8())?.let { return it }
                if (!more || size >= most) return null
                size *= 2
            }
        }
    }

    fun checked(answer: Answer): String = when (answer.code) {
        in 200..299 -> answer.text
        404, 410 -> fail(Reason.GONE, "nothing there (${answer.code})")
        401, 403, 429 -> fail(Reason.REFUSED, "request refused (${answer.code})")
        else -> throw IOException("$source answered ${answer.code}")
    }

    fun parse(text: String): JsonObject =
        try { JsonParser.parseString(text) as? JsonObject } catch (_: RuntimeException) { null } ?: fail(Reason.UNREADABLE, "the answer isn't json")

    fun fail(reason: Reason, message: String): Nothing = throw LookupException(source, reason, message)

    companion object {
        const val BROWSER = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"
    }
}

internal fun get(url: String): Request = Request.Builder().url(url).build()

// answers leave fields out or send null for them, so reading one never throws
internal fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
internal fun JsonElement?.array(key: String): JsonArray = (this as? JsonObject)?.get(key) as? JsonArray ?: JsonArray()
internal fun JsonElement?.objects(key: String): List<JsonObject> = array(key).filterIsInstance<JsonObject>()
internal fun JsonElement?.string(key: String): String? =
    (this as? JsonObject)?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.ifEmpty { null }
internal fun JsonElement?.number(key: String): Double? = string(key)?.toDoubleOrNull()
internal fun JsonElement?.flag(key: String): Boolean? = string(key)?.toBooleanStrictOrNull()

/** Every object called [key], however deep it is. */
internal fun JsonElement?.named(key: String): Sequence<JsonObject> = sequence {
    when (val here = this@named) {
        is JsonObject -> for ((name, value) in here.entrySet()) {
            if (name == key && value is JsonObject) yield(value)
            yieldAll(value.named(key))
        }
        is JsonArray -> for (value in here) yieldAll(value.named(key))
        else -> {}
    }
}

internal fun expiry(url: String, parameter: String): Long? = url.toHttpUrlOrNull()?.queryParameter(parameter)?.toLongOrNull()?.times(1000)

/** "7:10" or "1:02:03" in seconds. */
internal fun seconds(clock: String): Int? =
    if (!clock.matches(Regex("""\d{1,3}(:\d{2}){1,2}"""))) null else clock.split(':').fold(0) { sum, part -> sum * 60 + part.toInt() }

internal fun unescapeHtml(text: String): String = text.replace(Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|lt|gt|quot|apos|nbsp);")) { match ->
    when (val name = match.groupValues[1]) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> " "
        else -> (if (name[1] == 'x') name.drop(2).toInt(16) else name.drop(1).toInt())
            .takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: match.value
    }
}

/** "433K", "1,2 M", "226.160" or "4.3 लाख" as a number; null for a word this doesn't know. */
internal fun count(shown: String): Long? {
    val text = Normalizer.normalize(shown, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val number = text.trim().takeWhile { it.isDigit() || it in ".,' " }.trim()
    val unit = text.trim().substring(text.trim().indexOf(number) + number.length).trim().trimEnd('.')
    val digits = number.filter { it.isDigit() }.map { Character.digit(it, 10) }.joinToString("")
    if (digits.isEmpty()) return null
    // without a unit every mark only groups the digits
    if (unit.isEmpty()) return digits.toLongOrNull()
    val times = UNITS.entries.firstOrNull { unit in it.value }?.key ?: return null
    val decimals = number.indexOfLast { !it.isDigit() }.let { if (it < 0) 0 else number.length - it - 1 }
    return digits.toBigDecimal().movePointLeft(decimals).multiply(times.toBigDecimal()).toLong()
}

private val UNITS = mapOf(
    1_000L to "k tys tsd rb тыс mil b n हज़ार ہزار ألف آلاف 천 千",
    10_000L to "万 萬 만",
    100_000L to "लाख لاکھ",
    1_000_000L to "m mi mio mln mn jt tr млн مليون ملايين ملین",
    10_000_000L to "करोड़ کروڑ",
    100_000_000L to "億 亿 억",
).mapValues { (_, words) -> Normalizer.normalize(words, Normalizer.Form.NFKC).split(' ').toSet() }

/** The last answers, so reading a song and then its streams asks once. */
internal class Recent<V : Any>(private val keepMs: Long, private val size: Int = 128, private val now: () -> Long = System::currentTimeMillis) {
    private val entries = object : LinkedHashMap<String, Pair<Long, V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, V>>?) = size > this@Recent.size
    }

    @Synchronized fun get(key: String): V? {
        val (at, value) = entries[key] ?: return null
        if (now() - at < keepMs) return value
        entries.remove(key)
        return null
    }

    @Synchronized fun put(key: String, value: V) { entries[key] = now() to value }
    @Synchronized fun remove(key: String): V? = entries.remove(key)?.second
}

/** An anonymous id that a source hands out, asked for once and replaced when the source stops taking it. */
internal class HandedOut(private val key: String, private val memory: Memory?, private val ask: () -> String) {
    private var id: String? = null

    @Synchronized fun get(): String = id ?: (memory?.read(key)?.ifBlank { null } ?: fresh()).also { id = it }

    /** Several calls can find out about the same [old] id at once; only the first of them asks. */
    @Synchronized fun replace(old: String): String {
        val current = id
        return if (current != null && current != old) current else fresh().also { id = it }
    }

    /** Asks for a new one the next time, unless that already happened. */
    @Synchronized fun drop(old: String) {
        if (id != old) return
        id = null
        memory?.write(key, "")
    }

    private fun fresh() = ask().also { memory?.write(key, it) }
}
