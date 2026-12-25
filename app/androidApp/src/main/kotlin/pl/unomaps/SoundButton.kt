package pl.unomaps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Shows how much is said, and offers the three choices. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SoundButton(navigator: Navigator) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundButton(navigator.sound.icon, R.string.sound_label) { open = true }
        DropdownMenuPopup(open, { open = false }) {
            DropdownMenuGroup(MenuDefaults.groupShape(0, 1), Modifier.widthIn(min = 220.dp)) {
                val modes = SoundMode.entries
                modes.forEachIndexed { i, mode ->
                    DropdownMenuItem(
                        onClick = { navigator.choose(mode); open = false },
                        text = { Text(stringResource(mode.label)) },
                        shape = when (i) {
                            0 -> MenuDefaults.leadingItemShape
                            modes.lastIndex -> MenuDefaults.trailingItemShape
                            else -> MenuDefaults.middleItemShape
                        },
                        leadingIcon = { Icon(painterResource(mode.icon), null) },
                        trailingContent = if (mode == navigator.sound) {
                            { Icon(painterResource(R.drawable.ic_check), null) }
                        } else null,
                    )
                }
            }
        }
    }
}
