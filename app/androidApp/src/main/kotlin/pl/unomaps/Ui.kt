package pl.unomaps

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.colorResource
import androidx.compose.material3.MaterialShapes
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.remember
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon

/*
 * The pieces every list of choices in the app is made of: Material 3 Expressive segmented rows in named groups. A new
 * screen uses these, so that it looks like the others.
 */

/** The rows of one group, in order; a row may be left out with an ordinary `if`. */
class Rows {
    internal val all = mutableListOf<@Composable (ListItemShapes) -> Unit>()

    fun row(content: @Composable (ListItemShapes) -> Unit) {
        all += content
    }
}

/** Rows that belong together: rounded at the group's ends, barely apart, under a name. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Group(title: Int? = null, fill: Rows.() -> Unit) {
    val rows = Rows().apply(fill).all
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        title?.let {
            Text(
                stringResource(it),
                Modifier.sought(stringResource(it), MaterialTheme.shapes.medium, group = true).padding(start = 16.dp, top = 12.dp, bottom = 6.dp),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        rows.forEachIndexed { i, row -> row(ListItemDefaults.segmentedShapes(i, rows.size)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rowColours() = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)

/** The switch of every row that has one; the row itself is what is tapped. */
@Composable
fun OnOff(on: Boolean) = Switch(
    on, null,
    thumbContent = {
        Icon(painterResource(if (on) R.drawable.ic_check else R.drawable.ic_close), null, Modifier.size(SwitchDefaults.IconSize))
    },
)

/** Of buttons lying on a row: the ones not chosen a little lighter or darker than it, never of another tint. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun toggleColours() = with(MaterialTheme.colorScheme) {
    ToggleButtonDefaults.colors(
        containerColor = onSurface.copy(alpha = 0.08f).compositeOver(surfaceContainerHigh), contentColor = onSurfaceVariant,
        checkedContainerColor = primary, checkedContentColor = onPrimary,
    )
}

/** An icon on one of Material's shapes, to tell the rows apart at a glance. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShapeIcon(shape: RoundedPolygon, colour: Color, icon: Int) {
    Box(Modifier.size(40.dp).background(colour, shape.toShape()), Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = Color.White)
    }
}

/** The icon before an option, in the colour the row gives it. */
@Composable
fun RowIcon(icon: Int) {
    Icon(painterResource(icon), null, Modifier.size(24.dp))
}

/** A row that only says something: it does not react to a tap. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InfoRow(shapes: ListItemShapes, label: String, supporting: String, icon: Int) {
    SegmentedListItem(
        shapes = shapes, colors = rowColours(), modifier = Modifier.sought(label, shapes.shape), leadingContent = { RowIcon(icon) },
        supportingContent = { Text(supporting) }, verticalAlignment = Alignment.CenterVertically,
    ) { Text(label) }
}

/** A row that leads somewhere or does something. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ActionRow(
    shapes: ListItemShapes, label: String, onClick: () -> Unit,
    supporting: String? = null, leading: (@Composable () -> Unit)? = null,
) {
    SegmentedListItem(
        onClick = onClick, shapes = shapes, colors = rowColours(), modifier = Modifier.sought(label, shapes.shape), leadingContent = leading,
        supportingContent = supporting?.let { { Text(it) } },
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(label) }
}

/** A switch for something named at run time. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TextSwitchRow(
    shapes: ListItemShapes, label: String, supporting: String, on: Boolean, icon: Int, onChange: (Boolean) -> Unit,
) {
    SegmentedListItem(
        onClick = { onChange(!on) }, shapes = shapes, colors = rowColours(),
        modifier = Modifier.sought(label, shapes.shape).semantics { role = Role.Switch },
        leadingContent = { RowIcon(icon) },
        supportingContent = { Text(supporting) },
        verticalAlignment = Alignment.CenterVertically,
        trailingContent = { OnOff(on) },
    ) { Text(label) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SwitchRow(
    shapes: ListItemShapes, label: Int, on: Boolean, icon: Int, supporting: Int? = null, onChange: (Boolean) -> Unit,
) {
    SegmentedListItem(
        onClick = { onChange(!on) }, shapes = shapes, colors = rowColours(),
        modifier = Modifier.sought(stringResource(label), shapes.shape).semantics { role = Role.Switch },
        leadingContent = { RowIcon(icon) },
        supportingContent = supporting?.let { { Text(stringResource(it)) } },
        verticalAlignment = Alignment.CenterVertically,
        trailingContent = { OnOff(on) },
    ) { Text(stringResource(label)) }
}

/** One of several, each on its own row: for long names, or many of them. */
/** One of several whose name is put together: a numbered vehicle. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChoiceRow(shapes: ListItemShapes, label: String, supporting: String, chosen: Boolean, icon: Int, onClick: () -> Unit) {
    SegmentedListItem(
        selected = chosen, onClick = onClick, shapes = shapes, colors = rowColours(), modifier = Modifier.sought(label, shapes.shape),
        leadingContent = { RowIcon(icon) },
        supportingContent = { Text(supporting) },
        verticalAlignment = Alignment.CenterVertically,
        trailingContent = if (chosen) {
            { Icon(painterResource(R.drawable.ic_check), null) }
        } else null,
    ) { Text(label) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChoiceRow(
    shapes: ListItemShapes, label: Int, chosen: Boolean, icon: Int, supporting: Int? = null, onClick: () -> Unit,
) {
    SegmentedListItem(
        selected = chosen, onClick = onClick, shapes = shapes, colors = rowColours(), modifier = Modifier.sought(stringResource(label), shapes.shape),
        leadingContent = { RowIcon(icon) },
        supportingContent = supporting?.let { { Text(stringResource(it)) } },
        verticalAlignment = Alignment.CenterVertically,
        trailingContent = if (chosen) {
            { Icon(painterResource(R.drawable.ic_check), null) }
        } else null,
    ) { Text(stringResource(label)) }
}

/** One of a few short ones, side by side in a connected button group under what they are for. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ButtonsRow(
    shapes: ListItemShapes, label: String, options: List<T>, chosen: T, name: @Composable (T) -> String,
    leading: (@Composable () -> Unit)? = null, onChoose: (T) -> Unit,
) {
    SegmentedListItem(shapes = shapes, colors = rowColours(), modifier = Modifier.sought(label, shapes.shape)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                leading?.invoke()
                Text(label)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                options.forEachIndexed { i, option ->
                    ToggleButton(
                        checked = option == chosen,
                        onCheckedChange = { onChoose(option) },
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                        colors = toggleColours(),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(name(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

/** The themes side by side, each a sign over a word. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThemeRow(shapes: ListItemShapes, chosen: ThemeMode, onChoose: (ThemeMode) -> Unit) {
    val options = ThemeMode.shown
    SegmentedListItem(shapes = shapes, colors = rowColours()) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            options.forEachIndexed { i, option ->
                val name = stringResource(option.label)
                ToggleButton(
                    checked = option == chosen,
                    onCheckedChange = { onChoose(option) },
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton; contentDescription = name },
                    colors = toggleColours(),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(painterResource(option.icon), null, Modifier.size(22.dp))
                        Text(
                            stringResource(option.short), Modifier.clearAndSetSemantics {}, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** The colours to choose from, as spots of them in one line; the chosen one has a shape of its own. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccentRow(shapes: ListItemShapes, chosen: Accent, onChoose: (Accent) -> Unit) {
    SegmentedListItem(shapes = shapes, colors = rowColours()) {
        Row(Modifier.fillMaxWidth()) {
            Accent.shown.forEach { accent ->
                val on = accent == chosen
                val name = stringResource(accent.label)
                val fill = if (accent == Accent.System) colorResource(android.R.color.system_accent1_600) else accent.spot
                // The finger has the whole share of the line, not only the spot.
                Box(
                    Modifier.weight(1f).height(48.dp)
                        .selectable(on, interactionSource = null, indication = null, role = Role.RadioButton) { onChoose(accent) }
                        .semantics { contentDescription = name },
                    Alignment.Center,
                ) {
                    Box(
                        Modifier.size(36.dp).background(fill, if (on) MaterialShapes.Cookie9Sided.toShape() else CircleShape),
                        Alignment.Center,
                    ) {
                        val icon = if (on) R.drawable.ic_check else if (accent == Accent.System) R.drawable.ic_s_auto else null
                        icon?.let { Icon(painterResource(it), null, Modifier.size(20.dp), tint = Color.White) }
                    }
                }
            }
        }
    }
}

/** The shapes of the position marker, each shown as it will be drawn. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MarkerRow(shapes: ListItemShapes, chosen: MarkerStyle, onChoose: (MarkerStyle) -> Unit) {
    val options = MarkerStyle.shown
    SegmentedListItem(shapes = shapes, colors = rowColours()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RowIcon(R.drawable.ic_navigation)
                Text(stringResource(R.string.marker_style))
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                options.forEachIndexed { i, option ->
                    ToggleButton(
                        checked = option == chosen,
                        onCheckedChange = { onChoose(option) },
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                        colors = toggleColours(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 14.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Car(Modifier.size(28.dp, 48.dp), option)
                            Text(stringResource(option.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SliderRow(shapes: ListItemShapes, label: String, value: Int, range: IntRange, icon: Int, onChange: (Int) -> Unit) {
    SegmentedListItem(shapes = shapes, colors = rowColours(), modifier = Modifier.sought(label, shapes.shape)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RowIcon(icon)
                Text(label)
            }
            Slider(
                value.toFloat(), { onChange(Math.round(it)) },
                valueRange = range.first.toFloat()..range.last.toFloat(),
            )
        }
    }
}

/** A full page over the map: the way back with the title beside it, and a column that scrolls under it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PageScaffold(
    title: String, onBack: () -> Unit, key: Any? = null,
    /** At the far end of the title's line. */
    actions: @Composable RowScope.() -> Unit = {},
    /** In place of the title. */
    heading: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { if (heading != null) heading() else Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = actions,
                navigationIcon = {
                    FilledTonalIconButton(
                        onClick = onBack, shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.padding(horizontal = 8.dp).size(48.dp),
                    ) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                },
                scrollBehavior = scroll,
            )
        },
    ) { inside ->
        // Another list starts at its top.
        val position = remember(key) { ScrollState(0) }
        Column(
            Modifier.fillMaxSize().padding(inside).consumeWindowInsets(inside).imePadding().verticalScroll(position).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}
