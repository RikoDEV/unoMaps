package pl.unomaps

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.issuerFingerprints
import uniffi.unomaps_core.openServerList

/** Counts the servers taken from a link or the list, so that a page showing the addresses reads them again. */
var serversTaken by mutableIntStateOf(0)
    private set

private suspend fun answered(address: String, path: String): String? = try {
    Servers { listOf(address) }.ask("GET", path).takeIf { it.status == 200 }?.body?.decodeToString()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** With the port, if it has one: two servers on one host must not read alike. */
private fun hostOf(address: String) = Uri.parse(address.substringBefore('#')).authority ?: address

/** For each node and issuer in use, whether reports will get through: one line each, in words. */
private suspend fun compatibility(context: Context, nodes: List<String>, issuers: List<String>): String {
    val published = issuers.associateWith { issuer ->
        answered(issuer, "/issuer/keys")?.let { issuerFingerprints(it) }
    }
    return nodes.flatMap { node ->
        val trusted = answered(node, "/v1/trust")?.let { body ->
            runCatching {
                val keys = JSONObject(body).getJSONArray("keys")
                (0 until keys.length()).map(keys::getString)
            }.getOrNull()
        }
        issuers.map { issuer ->
            val line = when (takes(trusted, published[issuer])) {
                Takes.Yes -> R.string.servers_takes
                Takes.No -> R.string.servers_refuses
                Takes.Unknown -> R.string.servers_unknown
            }
            context.getString(line, hostOf(node), hostOf(issuer))
        }
    }.joinToString("\n")
}

/**
 * Asks before a server somebody offered takes the place of the ones in use. Nothing is sent to it before the yes; after
 * it, says whether its node takes its issuer's tokens, with a way back.
 */
@Composable
fun ServerOffer(community: Community, offer: ServerPair, onClose: () -> Unit) {
    val context = LocalContext.current
    /** What was in use and saved before the yes, to go back to. */
    var before by remember(offer) { mutableStateOf<Pair<List<SavedServer>, SavedServer?>?>(null) }
    var result by remember(offer) { mutableStateOf<String?>(null) }
    LaunchedEffect(before) {
        if (before != null) result = compatibility(context, listOf(offer.node), listOf(offer.issuer))
    }
    val taken = before
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = onClose,
        title = {
            val asking = if (taken == null) R.string.servers_offer_title else R.string.servers_taken_title
            Text(offer.name.ifEmpty { stringResource(asking) })
        },
        text = {
            Text(
                if (taken == null) {
                    stringResource(R.string.servers_offer_text, offer.node, offer.issuer) +
                        if (offer.contact.isEmpty()) "" else "\n\n" + offer.contact
                } else {
                    result ?: stringResource(R.string.servers_checking)
                },
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (taken == null) {
                        val saved = community.servers
                        before = saved to inUse(saved, community.ownNodes, community.ownIssuers)
                        val taking = SavedServer(offer.name, offer.node, offer.issuer)
                        if (inUse(saved, taking.nodes, taking.issuers) == null) community.servers = saved + taking
                        community.use(inUse(community.servers, taking.nodes, taking.issuers))
                        serversTaken++
                    } else {
                        onClose()
                    }
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(if (taken == null) R.string.servers_use else R.string.servers_done)) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    taken?.let { (saved, used) ->
                        community.use(used)
                        community.servers = saved
                        serversTaken++
                    }
                    onClose()
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(if (taken == null) R.string.servers_cancel else R.string.servers_undo)) }
        },
    )
}

/** The newest list its publisher signed, or null. One older than already seen is not taken: it may bring back the gone. */
private suspend fun publishedList(context: Context): ServerList? = try {
    val json = openServerList(http(BuildConfig.SERVERS_URL), BuildConfig.SERVERS_KEY)
    val list = json?.let { parseServerList(it, BuildConfig.DEBUG) }
    val prefs = context.getSharedPreferences("community", Context.MODE_PRIVATE)
    list?.takeIf { it.updated >= prefs.getLong("list.updated", 0) }
        ?.also { prefs.edit().putLong("list.updated", it.updated).apply() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** What asking a server has told. */
private data class Probe(
    val online: Boolean,
    val millis: Long = 0,
    val version: String = "",
    val api: Int? = null,
    val offers: List<String> = emptyList(),
    val takes: Takes = Takes.Unknown,
    val contact: String? = null,
    val at: Long = SystemClock.elapsedRealtime(),
)

/** A server asked this lately is not asked again, however often the page is opened or the button tapped. */
private const val ASK_AGAIN_MS = 10_000L

/** What has been heard, by the two addresses asked; kept while the app runs, for the sake of the above. */
private val probes = mutableStateMapOf<Pair<String, String>?, Probe>()

private suspend fun probe(server: SavedServer?): Probe {
    val node = Servers { addresses(server?.nodes, BuildConfig.NODE_URL) }
    suspend fun ask(of: Servers, path: String): Answer? = try {
        of.ask("GET", path)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    fun Answer?.json() = this?.takeIf { it.status == 200 }?.let { runCatching { JSONObject(it.body.decodeToString()) }.getOrNull() }
    // The first question also fetches the server's key, so it is the second that is timed.
    val trust = ask(node, "/v1/trust") ?: return Probe(online = false)
    val asked = SystemClock.elapsedRealtime()
    val said = ask(node, "/v1/info") ?: return Probe(online = false)
    val millis = SystemClock.elapsedRealtime() - asked
    val info = said.json()
    val trusted = trust.json()?.optJSONArray("keys")?.let { keys -> (0 until keys.length()).map(keys::optString) }
    val published = ask(Servers { addresses(server?.issuers, BuildConfig.ISSUER_URL) }, "/issuer/keys")
        ?.takeIf { it.status == 200 }?.let { runCatching { issuerFingerprints(it.body.decodeToString()) }.getOrNull() }
    val offers = info?.optJSONArray("offers")
    return Probe(
        online = true,
        millis = millis,
        // Somebody else's words: no more of them than a version takes.
        version = info?.optString("version").orEmpty().filterNot { it.isISOControl() }.take(20),
        api = info?.optInt("api", -1)?.takeIf { it >= 0 },
        offers = offers?.let { (0 until it.length()).map(it::optString) }.orEmpty(),
        takes = takes(trusted, published),
        contact = ask(node, "/v1/contact").json()?.optString("contact")
            ?.takeIf { it.length <= 254 && mailAddress.matches(it) },
    )
}

private val GOOD = Color(0xFF2E7D32)
private val DOUBTFUL = Color(0xFFEF6C00)
private val BAD = Color(0xFFC62828)
private val UNKNOWN = Color(0xFF757575)

private fun colourOf(probe: Probe?) = when {
    probe == null -> UNKNOWN
    !probe.online -> BAD
    probe.takes == Takes.No || fit(probe.api) != Fit.Same -> DOUBTFUL
    else -> GOOD
}

private val OFFERS = mapOf(
    "routing" to R.string.servers_offers_routing,
    "search" to R.string.servers_offers_search,
    "nearby" to R.string.servers_offers_nearby,
    "reviews" to R.string.servers_offers_reviews,
    "wiki" to R.string.servers_offers_wiki,
    "charging" to R.string.servers_offers_charging,
    "offline_routes" to R.string.servers_offers_offline_routes,
    "offline_places" to R.string.servers_offers_offline_places,
    "truck_limits" to R.string.servers_offers_truck_limits,
)

@Composable
private fun nameOf(server: SavedServer?): String = when {
    server == null -> stringResource(R.string.servers_builtin)
    server.name.isNotEmpty() -> server.name
    else -> addresses(server.nodes, BuildConfig.NODE_URL).firstOrNull()?.let(::hostOf).orEmpty()
}

/** In a word or two, for a row of the list. */
@Composable
private fun summaryOf(probe: Probe?): String = when {
    probe == null -> stringResource(R.string.servers_checking)
    !probe.online -> stringResource(R.string.servers_offline)
    probe.version.isEmpty() -> stringResource(R.string.servers_online, probe.millis)
    else -> stringResource(R.string.servers_online, probe.millis) + " · " + probe.version
}

/** The servers to switch between, the one in use told of in full. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ServersPage(community: Community, onFind: () -> Unit) {
    val context = LocalContext.current
    val servers = remember(serversTaken) { community.servers }
    val used = remember(serversTaken) { inUse(servers, community.ownNodes, community.ownIssuers) }
    var round by remember { mutableIntStateOf(0) }
    fun keyOf(server: SavedServer?) = server?.let { it.nodes to it.issuers }
    LaunchedEffect(servers, round) {
        // All at once: one that is silent must not hold up the others.
        (listOf<SavedServer?>(null) + servers).forEach { server ->
            val heard = probes[keyOf(server)]
            if (heard != null && SystemClock.elapsedRealtime() - heard.at < ASK_AGAIN_MS) return@forEach
            // Says that it is being asked, in place of what is old.
            probes.remove(keyOf(server))
            launch { probes[keyOf(server)] = probe(server) }
        }
    }
    var editing by remember { mutableStateOf<Edit?>(null) }
    var removing by remember { mutableStateOf<SavedServer?>(null) }

    val now = probes[keyOf(used)]
    Group(R.string.servers_in_use) {
        row {
            SegmentedListItem(
                shapes = it, colors = rowColours(), verticalAlignment = Alignment.CenterVertically,
                leadingContent = { ShapeIcon(shapeOf(Page.Servers), colourOf(now), R.drawable.ic_server) },
                supportingContent = { Text(summaryOf(now)) },
            ) { Text(nameOf(used), style = MaterialTheme.typography.titleLargeEmphasized) }
        }
        if (now != null && now.online) {
            row {
                val verdict = when (fit(now.api)) {
                    Fit.Same -> R.string.servers_fit_same
                    Fit.ServerOlder -> R.string.servers_fit_server_older
                    Fit.AppOlder -> R.string.servers_fit_app_older
                    Fit.Unsaid -> R.string.servers_fit_unsaid
                }
                val versions = stringResource(
                    R.string.servers_versions, BuildConfig.VERSION_NAME, now.version.ifEmpty { "?" },
                )
                InfoRow(it, versions, stringResource(verdict), R.drawable.ic_info)
            }
            row {
                val (label, note) = when (now.takes) {
                    Takes.Yes -> R.string.servers_reports_yes to R.string.servers_reports_yes_note
                    Takes.No -> R.string.servers_reports_no to R.string.servers_reports_no_note
                    Takes.Unknown -> R.string.servers_reports_unknown to R.string.servers_reports_unknown_note
                }
                InfoRow(it, stringResource(label), stringResource(note), R.drawable.ic_report)
            }
            val offered = now.offers.mapNotNull(OFFERS::get)
            if (offered.isNotEmpty()) row {
                val words = offered.map { id -> stringResource(id) }.joinToString(", ")
                InfoRow(it, stringResource(R.string.servers_offers), words, R.drawable.ic_check)
            }
            now.contact?.let { address ->
                row {
                    ActionRow(
                        it, stringResource(R.string.servers_operator),
                        { context.open(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null)) },
                        address, leading = { RowIcon(R.drawable.ic_s_building) },
                    )
                }
            }
        }
    }

    Group(R.string.servers_yours) {
        (listOf<SavedServer?>(null) + servers).forEach { server ->
            row { shapes ->
                var menu by remember { mutableStateOf(false) }
                val probe = probes[keyOf(server)]
                SegmentedListItem(
                    selected = server == used,
                    onClick = {
                        community.use(server)
                        serversTaken++
                    },
                    shapes = shapes, colors = rowColours(), verticalAlignment = Alignment.CenterVertically,
                    leadingContent = { RadioButton(server == used, null) },
                    supportingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(8.dp).background(colourOf(probe), CircleShape))
                            Text(summaryOf(probe))
                        }
                    },
                    trailingContent = server?.let {
                        {
                            Box {
                                IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.servers_more))
                                }
                                FloatingMenu(menu, { menu = false }) {
                                    fun choose(what: () -> Unit) {
                                        menu = false
                                        what()
                                    }
                                    DropdownMenuItem(
                                        { Text(stringResource(R.string.servers_edit)) }, { choose { editing = Edit(server) } },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_tune), null) },
                                    )
                                    val node = addresses(server.nodes, "").firstOrNull()
                                    val issuer = addresses(server.issuers, "").firstOrNull()
                                    if (node != null && issuer != null) DropdownMenuItem(
                                        { Text(stringResource(R.string.servers_share)) },
                                        {
                                            choose {
                                                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                                    .putExtra(Intent.EXTRA_TEXT, linkTo(node, issuer))
                                                context.startActivity(Intent.createChooser(send, null))
                                            }
                                        },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_s_share), null) },
                                    )
                                    DropdownMenuItem(
                                        { Text(stringResource(R.string.servers_remove)) }, { choose { removing = server } },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_s_remove), null) },
                                    )
                                }
                            }
                        }
                    },
                ) { Text(nameOf(server)) }
            }
        }
    }
    Text(
        stringResource(R.string.servers_note),
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Group {
        row {
            ActionRow(
                it, stringResource(R.string.servers_add), { editing = Edit(null) },
                leading = { RowIcon(R.drawable.ic_s_add) },
            )
        }
        // A build with no list, or no key to check it by, offers none.
        if (BuildConfig.SERVERS_URL.isNotEmpty() && BuildConfig.SERVERS_KEY.isNotEmpty()) row {
            ActionRow(
                it, stringResource(R.string.servers_find), onFind,
                stringResource(R.string.servers_find_note), leading = { RowIcon(R.drawable.ic_search) },
            )
        }
        row {
            ActionRow(
                it, stringResource(R.string.servers_check),
                {
                    // Not while still asking: each round would add to the questions on their way.
                    if ((listOf<SavedServer?>(null) + servers).all { server -> keyOf(server) in probes }) round++
                },
                leading = { RowIcon(R.drawable.ic_s_repeat) },
            )
        }
    }

    editing?.let { edit ->
        ServerForm(edit.server, { editing = null }) { saved ->
            val old = edit.server
            // A new one is added to be used; a changed one stays in use if it was. Before the list is written: switching
            // keeps whatever was in use, which would put the old addresses back beside the changed ones.
            if (old == null || old == used) community.use(saved)
            community.servers = if (old == null) servers + saved else servers.map { if (it == old) saved else it }
            serversTaken++
            editing = null
        }
    }
    removing?.let { server ->
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.servers_remove_title, nameOf(server))) },
            confirmButton = {
                Button(
                    onClick = {
                        if (server == used) community.use(null)
                        community.servers = community.servers - server
                        serversTaken++
                        removing = null
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.servers_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.servers_cancel))
                }
            },
        )
    }
}

/** The form is open: on a saved server, or on none yet. */
private class Edit(val server: SavedServer?)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ServerForm(server: SavedServer?, onClose: () -> Unit, onSave: (SavedServer) -> Unit) {
    var name by rememberSaveable { mutableStateOf(server?.name.orEmpty()) }
    var nodes by rememberSaveable { mutableStateOf(server?.nodes.orEmpty()) }
    var issuers by rememberSaveable { mutableStateOf(server?.issuers.orEmpty()) }
    var wrong by remember { mutableStateOf(false) }
    // An address is not prose: a keyboard that corrects it breaks it.
    val address = KeyboardOptions(
        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri,
    )
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = onClose,
        title = { Text(stringResource(if (server == null) R.string.servers_add else R.string.servers_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name, { name = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.servers_name)) },
                )
                OutlinedTextField(
                    nodes, { nodes = it; wrong = false }, Modifier.fillMaxWidth(), isError = wrong,
                    keyboardOptions = address, label = { Text(stringResource(R.string.servers_nodes)) },
                )
                OutlinedTextField(
                    issuers, { issuers = it; wrong = false }, Modifier.fillMaxWidth(), isError = wrong,
                    keyboardOptions = address, label = { Text(stringResource(R.string.servers_issuers)) },
                )
                Text(
                    stringResource(if (wrong) R.string.servers_bad_address else R.string.servers_form_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val all = addresses(nodes, "") + addresses(issuers, "")
                    if (addresses(nodes, "").isEmpty() || !all.all { acceptableAddress(it, BuildConfig.DEBUG) }) {
                        wrong = true
                    } else {
                        onSave(SavedServer(name.trim(), nodes.trim(), issuers.trim()))
                    }
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.servers_save)) }
        },
        dismissButton = {
            TextButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.servers_cancel)) }
        },
    )
}

/** The published list, on a screen of its own: fetched on opening it, which is the only time it is. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FindServersPage(community: Community) {
    val context = LocalContext.current
    var list by remember { mutableStateOf<ServerList?>(null) }
    var fetching by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var offer by remember { mutableStateOf<ServerPair?>(null) }
    LaunchedEffect(attempt) {
        fetching = true
        list = publishedList(context)
        fetching = false
    }
    val found = list
    if (fetching) {
        LoadingIndicator()
        Text(stringResource(R.string.servers_finding))
    } else if (found == null) {
        Group {
            row {
                ActionRow(
                    it, stringResource(R.string.servers_retry), { attempt++ },
                    stringResource(R.string.servers_no_list), leading = { RowIcon(R.drawable.ic_search) },
                )
            }
        }
    } else if (found.servers.isEmpty()) {
        Text(stringResource(R.string.servers_none))
    } else {
        Group {
            found.servers.forEach { server ->
                row { shapes ->
                    ActionRow(
                        shapes, server.name.ifEmpty { hostOf(server.node) }, { offer = server },
                        listOf(server.region, hostOf(server.node), server.contact).filter(String::isNotEmpty)
                            .joinToString(" · "),
                        leading = { RowIcon(R.drawable.ic_server) },
                    )
                }
            }
        }
    }
    offer?.let { ServerOffer(community, it) { offer = null } }
}
