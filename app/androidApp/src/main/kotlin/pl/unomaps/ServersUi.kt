package pl.unomaps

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

/** A row that checks, when tapped, whether the nodes in use take the issuers' tokens. */
fun Rows.compatibilityRow(community: Community) = row { shapes ->
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember(community.ownNodes, community.ownIssuers) { mutableStateOf<String?>(null) }
    ActionRow(
        shapes, stringResource(R.string.servers_check),
        {
            result = context.getString(R.string.servers_checking)
            scope.launch {
                result = compatibility(
                    context,
                    addresses(community.ownNodes, BuildConfig.NODE_URL),
                    addresses(community.ownIssuers, BuildConfig.ISSUER_URL),
                )
            }
        },
        result ?: stringResource(R.string.servers_check_note), leading = { RowIcon(R.drawable.ic_check) },
    )
}

/**
 * Asks before a server somebody offered takes the place of the ones in use. Nothing is sent to it before the yes; after
 * it, says whether its node takes its issuer's tokens, with a way back.
 */
@Composable
fun ServerOffer(community: Community, offer: ServerPair, onClose: () -> Unit) {
    val context = LocalContext.current
    var before by remember(offer) { mutableStateOf<Pair<String, String>?>(null) }
    var result by remember(offer) { mutableStateOf<String?>(null) }
    fun use(nodes: String, issuers: String) {
        community.ownNodes = nodes
        community.ownIssuers = issuers
        serversTaken++
    }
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
                        before = community.ownNodes to community.ownIssuers
                        use(offer.node, offer.issuer)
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
                    taken?.let { use(it.first, it.second) }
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

/** Checking and sharing the servers in use, and the way to the published list. */
@Composable
fun ServerTools(community: Community, onFind: () -> Unit) {
    val context = LocalContext.current
    val node = community.ownNodes.takeIf { it.isNotBlank() }?.let { addresses(it, "").firstOrNull() }
    val issuer = community.ownIssuers.takeIf { it.isNotBlank() }?.let { addresses(it, "").firstOrNull() }
    // A build with no list, or no key to check it by, offers none.
    val listed = BuildConfig.SERVERS_URL.isNotEmpty() && BuildConfig.SERVERS_KEY.isNotEmpty()
    Group {
        compatibilityRow(community)
        if (node != null && issuer != null) row {
            ActionRow(
                it, stringResource(R.string.servers_share),
                {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, linkTo(node, issuer))
                    context.startActivity(Intent.createChooser(send, null))
                },
                stringResource(R.string.servers_share_note), leading = { RowIcon(R.drawable.ic_s_share) },
            )
        }
        if (listed) row {
            ActionRow(
                it, stringResource(R.string.servers_find), onFind,
                stringResource(R.string.servers_find_note), leading = { RowIcon(R.drawable.ic_search) },
            )
        }
    }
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
