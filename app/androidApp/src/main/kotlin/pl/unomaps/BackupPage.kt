package pl.unomaps

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What to do once a folder has been chosen; a number above it is the days between automatic copies. */
private const val NOTHING = -1
private const val COPY = 0

/** Copies of the driver's data: where they go, when they are made, and bringing one back. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BackupPage(backups: Backups, navigator: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var then by rememberSaveable { mutableIntStateOf(NOTHING) }
    var found by remember { mutableStateOf<BackupData?>(null) }
    /** What opened the backup found, where a password had to be typed. */
    var opened by remember { mutableStateOf<BackupKey?>(null) }
    var asking by remember { mutableStateOf<LockedBackup?>(null) }
    var wrong by remember { mutableStateOf(false) }
    var setting by remember { mutableStateOf(false) }

    fun tell(words: Int) = Toast.makeText(context, words, Toast.LENGTH_LONG).show()
    fun work(what: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { what() } finally { busy = false } }
    }
    fun copy(auto: Boolean = false) = work {
        val made = withContext(Dispatchers.IO) { backups.copy(auto) }
        tell(if (made) R.string.backup_done else R.string.backup_not_done)
    }
    fun every(days: Int) {
        backups.every(days)
        // The first one at once, so that it is seen to work.
        if (days > 0) copy(auto = true)
    }

    val folder = rememberLauncherForActivityResult(PickFolder) { tree ->
        val next = then
        then = NOTHING
        if (tree == null) return@rememberLauncherForActivityResult
        try {
            backups.choose(tree)
        } catch (_: SecurityException) {
            // An app that lends its folder only until the phone restarts.
            return@rememberLauncherForActivityResult tell(R.string.backup_folder_gone)
        }
        if (next == COPY) copy() else if (next > 0) every(next)
    }
    val elsewhere = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { file ->
        if (file != null) work {
            val saved = withContext(Dispatchers.IO) { backups.saveTo(file) }
            tell(if (saved) R.string.backup_done else R.string.backup_not_done)
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) work {
            opened = null
            try {
                found = withContext(Dispatchers.IO) { backups.read(file) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (needs: NeedsPassword) {
                wrong = false
                asking = needs.locked
            } catch (_: NotABackup) {
                tell(R.string.backup_not_ours)
            } catch (_: NewerBackup) {
                tell(R.string.backup_newer)
            } catch (_: Exception) {
                tell(R.string.backup_unread)
            }
        }
    }
    fun <I> ManagedActivityResultLauncher<I, *>.open(input: I) = try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        tell(R.string.backup_no_picker)
    }
    fun protect(password: String?) = work {
        withContext(Dispatchers.Default) { backups.protect(password) }
        setting = false
        // With automatic copies on, the newest is at once what was asked for.
        val made = backups.days == 0 || backups.folder == null || withContext(Dispatchers.IO) { backups.copy(auto = true) }
        tell(if (!made) R.string.backup_not_done else if (password == null) R.string.backup_unlocked else R.string.backup_locked)
    }
    fun unlock(locked: LockedBackup, password: String) = work {
        try {
            val (backup, key) = withContext(Dispatchers.Default) { backups.unlock(locked, password) }
            asking = null
            opened = key
            found = backup
        } catch (_: WrongPassword) {
            wrong = true
        } catch (_: NotABackup) {
            asking = null
            tell(R.string.backup_not_ours)
        } catch (_: NewerBackup) {
            asking = null
            tell(R.string.backup_newer)
        }
    }
    fun pick(next: Int) {
        then = next
        folder.open(backups.folder)
    }

    Group {
        row {
            // Empty while it is being looked up.
            val name by produceState<String?>("", backups.folder, backups.failed) { value = backups.folderName() }
            val words = if (backups.folder == null) stringResource(R.string.backup_no_folder) else name ?: stringResource(R.string.backup_folder_gone)
            ActionRow(it, stringResource(R.string.backup_folder), { pick(NOTHING) }, words, leading = { RowIcon(R.drawable.ic_s_folder) })
        }
        row {
            ButtonsRow(
                it, stringResource(R.string.backup_mode), listOf(0, 1, 7), backups.days,
                { days ->
                    stringResource(
                        when (days) {
                            0 -> R.string.backup_manual
                            1 -> R.string.backup_daily
                            else -> R.string.backup_weekly
                        },
                    )
                },
                leading = { RowIcon(R.drawable.ic_s_clock) },
            ) { days ->
                if (days == backups.days || busy) return@ButtonsRow
                if (days > 0 && backups.folder == null) pick(days) else every(days)
            }
        }
        row {
            ActionRow(
                it, stringResource(R.string.backup_password), { if (!busy) setting = true },
                stringResource(if (backups.locked) R.string.backup_password_on else R.string.backup_password_off),
                leading = { RowIcon(R.drawable.ic_s_lock) },
            )
        }
        row {
            val last = when {
                backups.failed -> stringResource(R.string.backup_failed)
                backups.madeAt == 0L -> stringResource(R.string.backup_never)
                else -> whenMade(backups.madeAt)
            }
            InfoRow(it, stringResource(R.string.backup_last), last, if (backups.failed) R.drawable.ic_s_warning else R.drawable.ic_s_backup)
        }
    }
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        val wide = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        Button({ if (backups.folder == null) pick(COPY) else copy() }, ButtonDefaults.shapes(), Modifier.sought(stringResource(R.string.backup_now), CircleShape).then(wide), enabled = !busy) {
            Text(stringResource(R.string.backup_now))
        }
        FilledTonalButton(
            {
                if (navigator.driving || navigator.inCar) tell(R.string.backup_after_drive)
                // Some apps do not know the type of the file, so any may be picked; what is in it is checked.
                else restore.open(arrayOf("*/*"))
            },
            ButtonDefaults.shapes(), Modifier.sought(stringResource(R.string.backup_restore), CircleShape).then(wide), enabled = !busy,
        ) { Text(stringResource(R.string.backup_restore)) }
    }
    Group {
        row {
            ActionRow(
                it, stringResource(R.string.backup_elsewhere), { if (!busy) elsewhere.open(Backups.fileName()) },
                stringResource(R.string.backup_elsewhere_note), leading = { RowIcon(R.drawable.ic_s_share) },
            )
        }
    }
    Text(
        stringResource(R.string.backup_note, COPIES_KEPT) + "\n\n" +
            stringResource(if (backups.locked) R.string.backup_note_locked else R.string.backup_note_open),
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (setting) NewPassword(backups.locked, busy, { setting = false }, ::protect)
    asking?.let { locked -> AskPassword(wrong, busy, { asking = null }) { unlock(locked, it) } }
    found?.let { backup ->
        AlertDialog(
            onDismissRequest = { found = null },
            title = { Text(stringResource(R.string.backup_ask)) },
            text = {
                val holds = stringResource(
                    R.string.backup_ask_text, whenMade(backup.made), backup.places, backup.trucks, backup.trips.size,
                )
                Text(if (backup.servers) holds + "\n\n" + stringResource(R.string.backup_ask_servers) else holds)
            },
            confirmButton = {
                Button({
                    found = null
                    // One may have begun meanwhile, from the car.
                    if (navigator.driving || navigator.inCar) tell(R.string.backup_after_drive)
                    else {
                        // Driving mode has nothing to lose, and is where the app opens.
                        navigator.stopCruise()
                        backups.restore(backup, opened)
                    }
                }) { Text(stringResource(R.string.backup_do_restore)) }
            },
            dismissButton = { TextButton({ found = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A field for a password. */
@Composable
private fun PasswordField(value: String, label: Int, error: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
        isError = error != null, supportingText = error?.let { { Text(it) } }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    )
}

/** Sets, changes or takes away the password of the copies made from now on. */
@Composable
private fun NewPassword(on: Boolean, busy: Boolean, onClose: () -> Unit, onSet: (String?) -> Unit) {
    // Not saved with the screen: a password has no business in what Android keeps of it.
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val short = password.length < SHORTEST_PASSWORD
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(if (on) R.string.backup_password_change else R.string.backup_password_set)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_password_note))
                PasswordField(
                    password, R.string.backup_password_new,
                    if (short && password.isNotEmpty()) stringResource(R.string.backup_password_short, SHORTEST_PASSWORD) else null,
                ) { password = it }
                PasswordField(
                    again, R.string.backup_password_again,
                    if (again.isNotEmpty() && !password.startsWith(again)) stringResource(R.string.backup_password_differs) else null,
                ) { again = it }
                if (on) TextButton({ onSet(null) }, enabled = !busy) { Text(stringResource(R.string.backup_password_remove)) }
            }
        },
        confirmButton = {
            Button({ onSet(password) }, enabled = !busy && !short && password == again) { Text(stringResource(R.string.backup_password_save)) }
        },
        dismissButton = { TextButton(onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun AskPassword(wrong: Boolean, busy: Boolean, onClose: () -> Unit, onTry: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.backup_password_ask)) },
        text = {
            // Said of what was tried, not of what is being typed now.
            val error = if (wrong && !busy && password == tried) stringResource(R.string.backup_password_wrong) else null
            PasswordField(password, R.string.backup_password, error) { password = it }
        },
        confirmButton = {
            Button({ tried = password; onTry(password) }, enabled = !busy && password.isNotEmpty()) { Text(stringResource(R.string.backup_password_open)) }
        },
        dismissButton = { TextButton(onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun whenMade(at: Long): String = DateUtils.formatDateTime(
    LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)

/** A folder to be written to from now on, not only until the app is closed. */
private object PickFolder : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: android.content.Context, input: Uri?): Intent = super.createIntent(context, input).addFlags(
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
}
