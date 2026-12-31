package pl.unomaps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate

private enum class Format(val suffix: String, val type: String, val label: Int, val note: Int, val icon: Int) {
    Gpx("gpx", "application/gpx+xml", R.string.export_gpx, R.string.export_gpx_note, R.drawable.ic_s_map),
    Csv("csv", "text/csv", R.string.export_csv, R.string.export_csv_note, R.drawable.ic_s_folder),
}

/** Takes trips off the phone, to a file or to another app. `one` says a single trip was picked, not the list. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TripExportSheet(trips: List<Trip>, one: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    var format by rememberSaveable { mutableStateOf(Format.Gpx) }
    var recent by rememberSaveable { mutableStateOf(false) }
    val month = trips.filter { it.start >= System.currentTimeMillis() - MONTH_MS }
    val chosen = if (recent && !one) month else trips
    val name = "unomaps-trips-${LocalDate.now()}.${format.suffix}"
    val content = { if (format == Format.Gpx) gpx(chosen) else csv(chosen) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { file: Uri? ->
        if (file != null) {
            val written = context.attempt {
                contentResolver.openOutputStream(file, "wt")!!.use { it.write(content().toByteArray()) }
            }
            if (written) {
                Toast.makeText(context, R.string.export_saved, Toast.LENGTH_SHORT).show()
                onClose()
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(if (one) R.string.export_trip else R.string.export_trips),
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
            if (!one) Group(R.string.export_which) {
                row { ChoiceRow(it, R.string.export_all, !recent, R.drawable.ic_trips) { recent = false } }
                row { ChoiceRow(it, R.string.export_month, recent, R.drawable.ic_s_clock) { recent = true } }
            }
            Group(R.string.export_format) {
                Format.entries.forEach { f -> row { ChoiceRow(it, f.label, format == f, f.icon, f.note) { format = f } } }
            }
            Text(
                stringResource(R.string.export_warning),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { save.launch(name) }, shapes = ButtonDefaults.shapes(), enabled = chosen.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.export_save)) }
            OutlinedButton(
                onClick = { context.share(name, format.type, content()) },
                shapes = ButtonDefaults.shapes(), enabled = chosen.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.export_share)) }
        }
    }
}

/** Does what may fail for reasons outside the app, and says so if it did. */
private fun Context.attempt(act: Context.() -> Unit): Boolean = try {
    act()
    true
} catch (failed: Exception) {
    Log.w("unoMaps", "trips not exported", failed)
    Toast.makeText(this, R.string.export_failed, Toast.LENGTH_LONG).show()
    false
}

/** Hands the text to whichever app the driver picks, as a file only that app may read. */
private fun Context.share(name: String, type: String, text: String) {
    attempt {
        val folder = File(cacheDir, "export")
        // Nothing shared before is left lying around.
        folder.deleteRecursively()
        folder.mkdirs()
        val file = File(folder, name).apply { writeText(text) }
        val address = FileProvider.getUriForFile(this, "$packageName.export", file)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, address)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(name, address)
        startActivity(Intent.createChooser(send, null))
    }
}
