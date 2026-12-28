package pl.unomaps

import java.io.File
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Answers already had, kept on the phone so that a place opened or a search made again is there at once. Fresh ones are
 * given without asking anybody; an old one stands in where nobody answers.
 */
class AnswerCache(
    private val folder: File,
    private val room: Long = 24L shl 20,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val memory = object : LinkedHashMap<String, Pair<Long, ByteArray>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, ByteArray>>) = size > HELD
    }

    /** `kind` names what was asked, to forget all of one kind together; `asked` is the question in full. */
    private fun name(kind: String, asked: String) = kind + "-" +
        MessageDigest.getInstance("SHA-256").digest(asked.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun read(name: String): Pair<Long, ByteArray>? = synchronized(memory) { memory[name] }
        ?: runCatching { File(folder, name).let { it.lastModified() to it.readBytes() } }.getOrNull()
            ?.also { synchronized(memory) { memory[name] = it } }

    private fun write(name: String, body: ByteArray) {
        val at = now()
        synchronized(memory) { memory[name] = at to body }
        runCatching {
            folder.mkdirs()
            // Whole or not at all: a half-written answer would be read back as one.
            val part = File.createTempFile("part", null, folder)
            part.writeBytes(body)
            part.setLastModified(at)
            if (!part.renameTo(File(folder, name))) part.delete()
        }
    }

    /**
     * The answer to `asked`: the one kept if it is younger than `fresh`, else what `load` brings, which is kept if
     * `keep` says it is a whole answer. Where `load` fails, one no older than a week does.
     */
    suspend fun get(
        kind: String, asked: String, fresh: Long, keep: (ByteArray) -> Boolean = { true }, load: suspend () -> ByteArray,
    ): ByteArray = withContext(Dispatchers.IO) {
        val name = name(kind, asked)
        val held = read(name)
        if (held != null && now() - held.first in 0 until fresh) return@withContext held.second
        try {
            load().also { if (keep(it)) write(name, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            held?.takeIf { now() - it.first < STALE }?.second ?: throw failed
        }
    }

    fun forget(kind: String? = null) {
        synchronized(memory) { memory.keys.removeAll { kind == null || it.startsWith("$kind-") } }
        folder.listFiles().orEmpty().filter { kind == null || it.name.startsWith("$kind-") }.forEach { it.delete() }
    }

    /** The oldest go first once they take more than their room. */
    fun trim() {
        var held = 0L
        folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEach {
            held += it.length()
            if (held > room) it.delete()
        }
    }

    companion object {
        private const val HELD = 64
        private const val STALE = 7 * 24 * 60 * 60_000L
    }
}

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

/** How long an answer to a path stays fresh; null for what must be asked every time, such as a route in traffic. */
internal fun freshFor(path: String): Pair<String, Long>? = when (path.substringBefore('?')) {
    "/v1/search" -> "search" to 24 * HOUR
    "/v1/reverse" -> "reverse" to 24 * HOUR
    "/v1/nearby" -> "nearby" to HOUR
    "/v1/listed" -> "listed" to 24 * HOUR
    "/v1/reviews" -> "reviews" to 5 * MINUTE
    "/v1/wiki" -> "wiki" to 7 * 24 * HOUR
    "/v1/wiki/picture" -> "picture" to 7 * 24 * HOUR
    "/v1/photo" -> "photo" to 7 * 24 * HOUR
    "/v1/charging" -> "charging" to 24 * HOUR
    else -> null
}

/** The cache of the app, once it has a folder to keep it in. */
object Answers {
    var kept: AnswerCache? = null
        private set

    fun init(folder: File) {
        kept = AnswerCache(folder).also { thread(name = "trim") { it.trim() } }
    }

    /** What was searched and looked at, forgotten when the user asks for that. */
    fun forget(kind: String? = null) {
        kept?.forget(kind)
    }
}
