package pl.unomaps

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** A heading and what it says, both in words the app carries. */
private fun Rows.says(label: Int, text: Int, icon: Int) =
    row { InfoRow(it, stringResource(label), stringResource(text), icon) }

/** A server the app talks to, and the path it answers its operator's address on. */
private data class Operator(val label: Int, val address: String, val path: String)

private val mailAddress = Regex("[^\\s<>()\\[\\],;:\"@]+@[^\\s<>()\\[\\],;:\"@]+\\.[^\\s<>()\\[\\],;:\"@]+")

private fun hostOf(address: String) = Uri.parse(address.substringBefore('#')).host ?: address

private fun relayed(address: String) = !address.substringBefore('#').trimEnd('/').endsWith("/ohttp")

/** Every server in use: nodes, issuers, and the relays that carry requests to them. */
private fun operators(community: Community): List<Operator> {
    val nodes = addresses(community.ownNodes, BuildConfig.NODE_URL)
    val issuers = addresses(community.ownIssuers, BuildConfig.ISSUER_URL)
    // A relay's address is its own followed by the name of the server behind it, and it answers for itself.
    val relays = (nodes + issuers).filter(::relayed)
        .map { it.substringBefore('#').trimEnd('/').substringBeforeLast('/') }.distinct()
    return nodes.map { Operator(R.string.contact_node, it, "/v1/contact") } +
        issuers.map { Operator(R.string.contact_issuer, it, "/issuer/contact") } +
        relays.map { Operator(R.string.contact_relay, it, "/contact") }
}

/** The address a server declares, or null. It is someone else's text: only what reads as an e-mail address is taken. */
private suspend fun contactOf(operator: Operator): String? = try {
    val body = if (operator.label == R.string.contact_relay) {
        // The relay is asked in the open: nothing sealed for another server is meant for it.
        http(operator.address + operator.path)
    } else {
        val answer = Servers { listOf(operator.address) }.ask("GET", operator.path)
        check(answer.status == 200) { "server said ${answer.status}" }
        answer.body.decodeToString()
    }
    JSONObject(body).optString("contact").takeIf { it.length <= 254 && mailAddress.matches(it) }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** One server's operator, and a tap to write to them. */
private fun Rows.operator(operator: Operator) = row { shapes ->
    val context = LocalContext.current
    // Empty while asking; null when there is none to show.
    val contact by produceState<String?>("", operator) { value = contactOf(operator) }
    val label = stringResource(operator.label, hostOf(operator.address))
    val found = contact
    if (found.isNullOrEmpty()) {
        InfoRow(shapes, label, stringResource(if (found == null) R.string.contact_none else R.string.contact_asking), R.drawable.ic_s_building)
    } else {
        ActionRow(
            shapes, label,
            { context.open(Intent.ACTION_SENDTO, Uri.fromParts("mailto", found, null)) },
            found, leading = { RowIcon(R.drawable.ic_s_building) },
        )
    }
}

/**
 * The privacy policy, saying what the code does: a change to what is sent or kept belongs here and in
 * docs/privacy-policy.md too.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PrivacyPage(community: Community) {
    // An address that ends in the gateway's own path is the server itself; anything else is a relay's way to it.
    val node = addresses(community.ownNodes, BuildConfig.NODE_URL).firstOrNull()?.substringBefore('#').orEmpty()
    val direct = node.trimEnd('/').endsWith("/ohttp")
    val host = Uri.parse(node).host ?: node
    Text(
        stringResource(R.string.privacy_updated), Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Group {
        says(R.string.privacy_short, R.string.privacy_short_text, R.drawable.ic_info)
    }
    Group(R.string.privacy_now) {
        row {
            InfoRow(
                it, host, stringResource(if (direct) R.string.privacy_direct else R.string.privacy_relayed, host),
                R.drawable.ic_server,
            )
        }
        row { InfoRow(it, stringResource(R.string.privacy_logs_title), stringResource(R.string.privacy_logs), R.drawable.ic_s_document) }
    }
    Group(R.string.privacy_received) {
        says(R.string.privacy_route, R.string.privacy_route_text, R.drawable.ic_s_road)
        says(R.string.privacy_drive, R.string.privacy_drive_text, R.drawable.ic_navigation)
        says(R.string.privacy_search, R.string.privacy_search_text, R.drawable.ic_s_map)
        says(R.string.privacy_download, R.string.privacy_download_text, R.drawable.ic_s_download)
        says(R.string.privacy_reports, R.string.privacy_reports_text, R.drawable.ic_report)
        says(R.string.privacy_speed, R.string.privacy_speed_text, R.drawable.ic_speed)
        says(R.string.privacy_device, R.string.privacy_device_text, R.drawable.ic_s_key)
    }
    Group(R.string.privacy_others) {
        row { InfoRow(it, "OpenFreeMap", stringResource(R.string.privacy_tiles_text), R.drawable.ic_s_globe) }
        says(R.string.privacy_places, R.string.privacy_places_text, R.drawable.ic_s_globe)
        says(R.string.privacy_wiki, R.string.privacy_wiki_text, R.drawable.ic_info)
        says(R.string.privacy_voice, R.string.privacy_voice_text, R.drawable.ic_s_speaker)
        says(R.string.privacy_custom, R.string.privacy_custom_text, R.drawable.ic_server)
        says(R.string.privacy_plugins, R.string.privacy_plugins_text, R.drawable.ic_s_globe)
        if (BuildConfig.SERVERS_URL.isNotEmpty()) {
            says(R.string.privacy_list, R.string.privacy_list_text, R.drawable.ic_s_globe)
        }
    }
    Group(R.string.privacy_kept) {
        says(R.string.privacy_kept_routes, R.string.privacy_kept_routes_text, R.drawable.ic_s_clock)
        says(R.string.privacy_kept_reports, R.string.privacy_kept_reports_text, R.drawable.ic_s_clock)
        says(R.string.privacy_kept_speed, R.string.privacy_kept_speed_text, R.drawable.ic_s_clock)
        says(R.string.privacy_kept_device, R.string.privacy_kept_device_text, R.drawable.ic_s_clock)
        says(R.string.privacy_kept_errors, R.string.privacy_kept_errors_text, R.drawable.ic_s_clock)
    }
    Group {
        says(R.string.privacy_phone, R.string.privacy_phone_text, R.drawable.ic_s_phone)
    }
    Group(R.string.privacy_why) {
        says(R.string.privacy_why_service, R.string.privacy_why_service_text, R.drawable.ic_check)
        says(R.string.privacy_why_abuse, R.string.privacy_why_abuse_text, R.drawable.ic_s_lock)
        says(R.string.privacy_why_traffic, R.string.privacy_why_traffic_text, R.drawable.ic_speed)
        says(R.string.privacy_why_consent, R.string.privacy_why_consent_text, R.drawable.ic_check)
    }
    Group(R.string.privacy_rights) {
        says(R.string.privacy_rights_row, R.string.privacy_rights_text, R.drawable.ic_person)
        says(R.string.privacy_who, R.string.privacy_who_text, R.drawable.ic_s_building)
    }
    Group(R.string.privacy_contact) {
        operators(community).forEach { operator(it) }
    }
}
