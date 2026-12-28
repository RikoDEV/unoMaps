package pl.unomaps

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A library that ships with the app, as tools/licenses.py listed it. */
data class Library(val name: String, val version: String, val licence: String, val url: String?, val notices: List<String>)

private fun JSONArray.strings() = (0 until length()).map { getString(it) }

/** The libraries, each with the texts of its own licence files. */
private fun libraries(context: Context): List<Library> {
    val all = JSONObject(context.assets.open("licenses.json").bufferedReader().use { it.readText() })
    val texts = all.getJSONObject("texts")
    val list = all.getJSONArray("libraries")
    return (0 until list.length()).map { i ->
        val l = list.getJSONObject(i)
        Library(
            l.getString("name"), l.getString("version"), l.getString("licence"),
            l.optString("url").takeIf { !l.isNull("url") },
            l.getJSONArray("notices").strings().map(texts::getString),
        )
    }
}

/** What the map and the search are made of; the licences of most of it ask to be named. */
private val services = mapSources + listOf(
    "Photon (komoot)" to "https://photon.komoot.io",
    "Overpass API" to "https://overpass-api.de",
    // Reviews are their authors', under CC BY 4.0.
    "Mangrove Reviews (CC BY 4.0)" to "https://mangrove.reviews",
    "Wikipedia (CC BY-SA 4.0)" to "https://www.wikipedia.org",
    // Photos are their authors', named under each.
    "Wikimedia Commons, Wikidata" to "https://commons.wikimedia.org",
    "Valhalla" to "https://github.com/valhalla/valhalla",
    // Road incidents, where a node has them: named so, as the access point's terms ask.
    "Krajowy Punkt Dostępowy GDDKiA" to "https://kpd.gddkia.gov.pl",
)

private const val AUTHOR = "RikoDEV"
private const val AUTHOR_PAGE = "https://github.com/RikoDEV"
private const val SOURCE = "https://github.com/RikoDEV/unoMaps"

/** The app's name and version under its mark. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Heading() {
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(96.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
            Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_navigation), null, Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text("unoMaps", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.headlineMediumEmphasized)
        Text(
            stringResource(R.string.about_version_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.about_tagline), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun AboutPage(onPrivacy: () -> Unit, onLicences: () -> Unit) {
    val links = LocalUriHandler.current
    // A phone without a browser has nothing to open a link with.
    fun open(url: String) {
        runCatching { links.openUri(url) }
    }
    Heading()
    Group(R.string.about_project) {
        row {
            ActionRow(
                it, stringResource(R.string.about_source), { open(SOURCE) }, SOURCE.removePrefix("https://"),
                leading = { RowIcon(R.drawable.ic_s_split) },
            )
        }
        row {
            ActionRow(
                it, stringResource(R.string.about_issue), { open("$SOURCE/issues") },
                stringResource(R.string.about_issue_note), leading = { RowIcon(R.drawable.ic_report) },
            )
        }
        row {
            ActionRow(
                it, stringResource(R.string.about_licence), { open("$SOURCE/blob/main/LICENSE") }, "AGPL-3.0-or-later",
                leading = { RowIcon(R.drawable.ic_s_document) },
            )
        }
        row {
            ActionRow(
                it, stringResource(R.string.privacy_title), onPrivacy, stringResource(R.string.privacy_note),
                leading = { RowIcon(R.drawable.ic_s_lock) },
            )
        }
    }
    Group(R.string.about_author) {
        row {
            ActionRow(
                it, AUTHOR, { open(AUTHOR_PAGE) }, stringResource(R.string.about_author_note),
                leading = { RowIcon(R.drawable.ic_person) },
            )
        }
    }
    Group(R.string.about_data) {
        services.forEach { (name, url) -> row { ActionRow(it, name, { open(url) }, leading = { RowIcon(R.drawable.ic_s_globe) }) } }
    }
    Group(R.string.about_software) {
        row {
            ActionRow(
                it, stringResource(R.string.licences), onLicences, stringResource(R.string.licences_note),
                leading = { RowIcon(R.drawable.ic_s_document) },
            )
        }
    }
}

/** First the licences and how many use each; then the libraries under one, and each one's own text. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LicencesPage(licence: String?, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val all by produceState<List<Library>?>(null) { value = withContext(Dispatchers.IO) { libraries(context) } }
    var open by remember { mutableStateOf<Library?>(null) }
    val list = all
    if (list == null) {
        LoadingIndicator()
    } else if (licence == null) {
        Group {
            list.groupBy { it.licence }.toList().sortedByDescending { it.second.size }.forEach { (name, using) ->
                row { ActionRow(it, name, { onOpen(name) }, stringResource(R.string.licence_count, using.size)) }
            }
        }
    } else {
        Group {
            list.filter { it.licence == licence }.forEach { library ->
                row { ActionRow(it, library.name, { open = library }, library.version) }
            }
        }
    }
    open?.let { library ->
        ModalBottomSheet({ open = null }) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(library.name, style = MaterialTheme.typography.titleLargeEmphasized)
                Text("${library.version} · ${library.licence}", color = MaterialTheme.colorScheme.primary)
                library.url?.let { url ->
                    FilledTonalButton(onClick = { links.openUri(url) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.licence_source)) }
                }
                if (library.notices.isEmpty()) {
                    Text(stringResource(R.string.licence_none), style = MaterialTheme.typography.bodySmall)
                }
                library.notices.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
