package pl.unomaps

import java.io.InputStream
import java.io.ByteArrayOutputStream
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val JOB = 1
private const val DAY_MS = 24 * 60 * 60_000L
/** Automatic copies kept; the ones made by hand are never deleted. */
const val COPIES_KEPT = 5
/** More than any backup takes: 500 long trips are a few megabytes. */
private const val LARGEST = 64 * 1024 * 1024
private const val JSON_TYPE = "application/json"

/**
 * Copies of what the driver set and collected, as files in a folder they chose: made by hand, or by Android's own
 * scheduler. What is in them is in Backup.kt.
 */
class Backups(private val app: Context) {
    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val resolver get() = app.contentResolver
    /** Copies are made one at a time, whoever asks. */
    private val turn = Any()

    var folder by mutableStateOf(prefs.getString("folder", null)?.let(Uri::parse))
        private set
    /** Days between automatic copies; 0 when they are only made by hand. */
    var days by mutableIntStateOf(prefs.getInt("days", 0))
        private set
    var madeAt by mutableLongStateOf(prefs.getLong("madeAt", 0))
        private set
    /** The last copy to the folder could not be made. */
    var failed by mutableStateOf(prefs.getBoolean("failed", false))
        private set

    /** Made from the driver's password, if there is one. It lies beside the very data it guards the copies of. */
    private var key by mutableStateOf(
        runCatching {
            val from = Base64.getDecoder()
            BackupKey(from.decode(prefs.getString("key", null)!!), from.decode(prefs.getString("salt", null)!!), prefs.getInt("rounds", 0))
        }.getOrNull(),
    )
    val locked get() = key != null

    /** Copies made from now on open only with this password; null for none. Takes a moment. */
    fun protect(password: String?) = keep(password?.let { backupKey(it) })

    private fun keep(new: BackupKey?) = synchronized(turn) {
        // Without the digest the next automatic copy is made even if nothing else has changed.
        val edit = prefs.edit().remove("digest").remove("key").remove("salt").remove("rounds")
        if (new != null) {
            val to = Base64.getEncoder()
            edit.putString("key", to.encodeToString(new.key)).putString("salt", to.encodeToString(new.salt)).putInt("rounds", new.rounds)
        }
        // At once: a copy must not be made without a password that was seen to be set.
        edit.commit()
        key = new
    }

    /** The name of the folder, or null where it can no longer be reached. */
    suspend fun folderName(): String? = withContext(Dispatchers.IO) { folder?.let { name(inside(it)) } }

    private fun inside(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun name(document: Uri): String? = runCatching {
        resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    fun choose(tree: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(tree, both)
        val old = folder
        if (old == tree) return
        synchronized(turn) {
            // What was copied to the old folder stays there and is no longer looked after.
            prefs.edit().putString("folder", tree.toString()).remove("digest").remove("lastCopy").remove("autoCopies").apply()
            folder = tree
        }
        old?.let { runCatching { resolver.releasePersistableUriPermission(it, both) } }
    }

    fun every(days: Int) {
        this.days = days
        prefs.edit().putInt("days", days).apply()
        schedule()
    }

    /**
     * Asks Android to look in once a day. It forgets that when the phone restarts, so this is done whenever the app
     * starts: before that there is nothing new to copy.
     */
    fun schedule() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (days == 0) return jobs.cancel(JOB)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(app, BackupJob::class.java)).setPeriodic(DAY_MS)
                .setRequiresBatteryNotLow(true).build(),
        )
    }

    private val tripsFile get() = File(app.filesDir, "trips.json")

    private fun stores(): Stores =
        backedUp(listOf("settings", "community", "trucks", "trips", "reviews").associateWith { store(it).all })

    private fun store(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun body() = backupBody(stores(), readTrips(tripsFile))

    private fun text(body: JSONObject): ByteArray {
        val plain = backupText(body, System.currentTimeMillis(), BuildConfig.VERSION_NAME)
        return (key?.let { lockBackup(plain, it) } ?: plain).toByteArray()
    }

    /** Makes a copy in the folder. False if it could not be made; then nothing older is touched. */
    fun copy(auto: Boolean): Boolean = synchronized(turn) {
        val made = try {
            write(auto)
            true
        } catch (error: Exception) {
            // Of many kinds: the folder deleted, its card taken out, the permission withdrawn, no room left.
            Log.w("unoMaps", "no backup made", error)
            false
        }
        failed = !made
        prefs.edit().putBoolean("failed", failed).apply()
        if (made) {
            madeAt = System.currentTimeMillis()
            prefs.edit().putLong("madeAt", madeAt).apply()
            if (auto) prefs.edit().putLong("autoAt", madeAt).apply()
        }
        made
    }

    private fun write(auto: Boolean) {
        val tree = folder ?: throw IOException("no folder chosen")
        val body = body()
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        // Nothing new, and the last copy is still there: another would only push an older one out.
        val last = prefs.getString("lastCopy", null)?.let(Uri::parse)
        if (auto && digest == prefs.getString("digest", null) && last != null && name(last) != null) return

        val bytes = text(body)
        val copy = DocumentsContract.createDocument(resolver, inside(tree), JSON_TYPE, fileName(auto))
            ?: throw IOException("the folder took no file")
        try {
            put(copy, bytes)
            val back = resolver.openInputStream(copy)?.use { it.readBytes() }
            if (!bytes.contentEquals(back)) throw IOException("the copy differs from what was written")
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, copy) }
            throw error
        }
        val edit = prefs.edit().putString("digest", digest).putString("lastCopy", copy.toString())
        if (auto) {
            val all = prefs.getString("autoCopies", "").orEmpty().lines().filter(String::isNotEmpty) + copy.toString()
            all.dropLast(COPIES_KEPT).forEach { old -> runCatching { DocumentsContract.deleteDocument(resolver, Uri.parse(old)) } }
            edit.putString("autoCopies", all.takeLast(COPIES_KEPT).joinToString("\n"))
        }
        edit.apply()
    }

    private fun put(document: Uri, bytes: ByteArray) =
        (resolver.openOutputStream(document, "wt") ?: throw IOException("cannot be written")).use { it.write(bytes) }

    /** The automatic copy, if it is time for one. */
    fun auto() {
        if (backupDue(days, prefs.getLong("autoAt", 0), System.currentTimeMillis())) copy(auto = true)
    }

    /** Writes a copy to a file of the driver's choosing, wherever that is. */
    fun saveTo(file: Uri): Boolean = try {
        put(file, text(body()))
        true
    } catch (error: Exception) {
        Log.w("unoMaps", "no backup saved", error)
        false
    }

    /** What is in the file. Throws [NeedsPassword] if only the driver can open it. */
    fun read(file: Uri): BackupData {
        val bytes = resolver.openInputStream(file)?.use { it.upTo(LARGEST + 1) } ?: throw IOException("cannot be read")
        if (bytes.size > LARGEST) throw NotABackup()
        val text = bytes.decodeToString()
        val locked = LockedBackup.of(text) ?: return readBackup(text)
        val own = key?.takeIf(locked::madeWith) ?: throw NeedsPassword(locked)
        return readBackup(locked.open(own))
    }

    /** Opens a locked backup, with the key it opened to: a phone without a password goes on using that one. */
    fun unlock(locked: LockedBackup, password: String): Pair<BackupData, BackupKey> {
        val opened = backupKey(password, locked.salt, locked.rounds)
        return readBackup(locked.open(opened)) to opened
    }

    /**
     * Puts a backup in place and starts the app afresh: everything on screen holds the old settings and would write them
     * back. On the main thread, so that nothing does in between.
     */
    fun restore(backup: BackupData, opened: BackupKey? = null) {
        if (key == null && opened != null) keep(opened)
        val after = restored(backup.stores, stores())
        storeTrips(tripsFile, allTrips(readTrips(tripsFile), backup.trips))
        for ((name, values) in after) {
            val edit = store(name).edit()
            (backedUpIn(name) - values.keys).forEach(edit::remove)
            for ((key, value) in values) when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.map(Any?::toString).toSet())
            }
            edit.commit()
        }
        prefs.edit().putBoolean("restored", true).commit()
        app.startActivity(Intent.makeRestartActivityTask(ComponentName(app, MainActivity::class.java)))
        exitProcess(0)
    }

    /** Called as the app starts. */
    fun begin() {
        if (prefs.getBoolean("restored", false)) {
            prefs.edit().remove("restored").apply()
            Toast.makeText(app, R.string.backup_restored, Toast.LENGTH_LONG).show()
        }
        thread(name = "backups") { schedule() }
    }

    companion object {
        fun fileName(auto: Boolean = false): String =
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.ROOT))
                .let { if (auto) "unoMaps-auto-$it.json" else "unoMaps-$it.json" }
    }
}

/** Woken by Android once a day while automatic copies are on. */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "backup") {
            (application as App).backups.auto()
            // One that failed is tried again tomorrow: it stays due.
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

/** The first `most` bytes, or all there are. The platform's own way of asking this is newer than the phones served. */
internal fun InputStream.upTo(most: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val part = ByteArray(64 * 1024)
    while (out.size() < most) {
        val got = read(part, 0, minOf(part.size, most - out.size()))
        if (got < 0) break
        out.write(part, 0, got)
    }
    return out.toByteArray()
}
