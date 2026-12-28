package pl.unomaps

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.toArgb
import androidx.graphics.shapes.toPath
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.SectionState
import uniffi.unomaps_core.categoryOf

private const val BIN = 0xCC202124.toInt()

/** Whether a finger this far from the middle of the bin drops into it; anywhere below it does too. `dp` is in pixels. */
fun overBin(right: Float, down: Float, dp: Float): Boolean = abs(right) <= 88 * dp && down >= -72 * dp

/**
 * The floating button over other apps: speed and limit, what is coming, and a tap away from reporting. Plain views,
 * as there is no activity to hold a Compose screen, shaped and coloured like the cards in the app.
 */
@SuppressLint("ViewConstructor", "SetTextI18n", "ClickableViewAccessibility")
class Bubble(private val context: Context, private val scope: CoroutineScope, private val navigator: Navigator) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private var updating: Job? = null
    private var expanded = false
    /** Where to drop the pill to be rid of it: there only while it is dragged. */
    private var bin: View? = null

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun rounded(colour: Int, radius: Int = 28) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(radius).toFloat()
    }

    /** The colours of AppTheme that the bubble needs. */
    private class Palette(val card: Int, val ink: Int, val soft: Int, val onSoft: Int, val strong: Int, val onStrong: Int)

    private fun palette() = appColours(context, navigator.dark).let {
        Palette(
            it.surfaceContainerLowest.toArgb(), it.onSurface.toArgb(), it.secondaryContainer.toArgb(),
            it.onSecondaryContainer.toArgb(), it.primary.toArgb(), it.onPrimary.toArgb(),
        )
    }

    private fun text(size: Float, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, 800, false)
    }

    private fun button(label: String, fill: Int, ink: Int, onClick: () -> Unit) = text(16f, bold = true).apply {
        text = label
        setTextColor(ink)
        background = rounded(fill)
        minHeight = dp(56)
        minWidth = dp(112)
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { onClick() }
    }

    /** The reports worth a button over another app. */
    private val quick = listOf(
        Kind.POLICE to R.string.kind_police, Kind.CRASH to R.string.kind_crash,
        Kind.OBJECT to R.string.bubble_object, Kind.SPEED_CAMERA to R.string.bubble_camera,
    )

    private fun shortcut(kind: Kind, label: String, ink: Int, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val category = kind.category()
        val badge = FrameLayout(context).apply {
            background = ShapeDrawable(PathShape(badgePolygon(category).toPath(), 1f, 1f)).apply {
                paint.color = badgeColour(category).toArgb()
            }
            val glyph = ImageView(context).apply { setImageResource(kindGlyph(kind.wire())) }
            // A triangle's middle is below the middle of its box.
            val triangle = category == Category.HAZARD
            addView(
                glyph,
                FrameLayout.LayoutParams(dp(if (triangle) 26 else 32), dp(if (triangle) 26 else 32), Gravity.CENTER)
                    .apply { topMargin = if (triangle) dp(9) else 0 },
            )
        }
        addView(badge, LinearLayout.LayoutParams(dp(60), dp(60)))
        addView(
            text(12f, bold = true).apply {
                text = label
                setTextColor(ink)
                maxLines = 1
                setPadding(0, dp(4), 0, dp(2))
            },
        )
        contentDescription = label
        setOnClickListener { onClick() }
    }

    private fun spaced(top: Int = 6) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    fun show() {
        if (root != null || !Settings.canDrawOverlays(context)) return
        val speed = text(22f, bold = true)
        val unit = text(11f, bold = true).apply { text = "km/h" }
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        val limit = text(18f, bold = true).apply {
            setTextColor(Color.BLACK)
            background = ring
        }
        val numbers = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(speed)
            addView(unit)
        }
        // Stands in the sign's place while no limit is known. The launcher's picture has wide margins: scaled past them.
        val logo = ImageView(context).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            scaleX = 1.7f
            scaleY = 1.7f
        }
        // The speed pill of the app: sign and speed, filled amber or red over the limit.
        val face = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(limit, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(logo, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(numbers, LinearLayout.LayoutParams(dp(62), dp(44)))
        }
        val line = text(15f, bold = true).apply {
            maxWidth = dp(240)
            compoundDrawablePadding = dp(8)
            setPadding(dp(8), 0, dp(8), dp(2))
        }
        // A section: what each number is, on the colour of how it is going.
        val sectionTitle = text(12f, bold = true).apply { text = context.getString(R.string.section_title) }
        val average = text(24f, bold = true)
        val averageCaption = text(11f).apply { text = context.getString(R.string.section_avg) }
        val left = text(24f, bold = true)
        val leftCaption = text(11f).apply { text = context.getString(R.string.section_to_go) }
        fun column(number: View, caption: View) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = dp(88)
            addView(number)
            addView(caption)
        }
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(sectionTitle)
            addView(
                LinearLayout(context).apply {
                    addView(column(average, averageCaption))
                    addView(column(left, leftCaption))
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) },
            )
        }
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            elevation = dp(6).toFloat()
            // As wide as it needs: filling the panel, it would be cut to the width of whatever is under it.
            addView(
                face,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(section, spaced())
            addView(line, spaced())
            addView(buttons)
        }
        val place = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(120)
        }
        var touched = 0f to 0f
        var from = 0 to 0
        var moved = false
        var over = false
        fun aim(event: MotionEvent) {
            val target = bin ?: showBin().also { bin = it }
            // Not laid out yet, it has no place.
            if (target.height == 0) return
            val at = IntArray(2).also(target::getLocationOnScreen)
            val now = overBin(
                event.rawX - (at[0] + target.width / 2f), event.rawY - (at[1] + target.height / 2f), dp(1).toFloat(),
            )
            if (now == over) return
            over = now
            if (now) panel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            panel.animate().alpha(if (now) 0.5f else 1f).setDuration(120)
            (target as FrameLayout).getChildAt(0).apply {
                background = rounded(if (now) 0xFFD93025.toInt() else BIN, 32)
                animate().scaleX(if (now) 1.25f else 1f).scaleY(if (now) 1.25f else 1f).setDuration(120)
            }
        }
        val hold = View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    touched = event.rawX to event.rawY
                    from = place.x to place.y
                    moved = false
                    over = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touched.first
                    val dy = event.rawY - touched.second
                    val slop = ViewConfiguration.get(context).scaledTouchSlop
                    if (moved || abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        // Kept on the screen, or the next drag would first have to make up what went past its edge.
                        val screen = context.resources.displayMetrics
                        place.x = (from.first + dx.toInt()).coerceIn(0, maxOf(0, screen.widthPixels - panel.width))
                        place.y = (from.second + dy.toInt()).coerceIn(0, maxOf(0, screen.heightPixels - panel.height))
                        windows.updateViewLayout(panel, place)
                        aim(event)
                    }
                }
                MotionEvent.ACTION_UP -> when {
                    !moved -> expanded = !expanded
                    over -> {
                        hide()
                        navigator.pillDropped()
                    }
                    else -> hideBin()
                }
                MotionEvent.ACTION_CANCEL -> {
                    hideBin()
                    panel.animate().alpha(1f)
                }
            }
            true
        }
        face.setOnTouchListener(hold)

        var drawn: Any? = null
        fun draw() {
            val watcher = navigator.watcher
            val colours = palette()
            val over = when (navigator.colour) {
                SpeedColour.Normal -> null
                SpeedColour.Amber -> 0xFFF9AB00.toInt() to Color.BLACK
                SpeedColour.Red -> 0xFFD93025.toInt() to Color.WHITE
            }
            // Half the first row's height, so that alone it is a capsule; the whole turns amber, then red.
            panel.background = rounded(colours.card, 25)
            face.background = over?.let { rounded(it.first, 22) }
            speed.setTextColor(over?.second ?: colours.ink)
            unit.setTextColor(over?.second ?: colours.ink)
            line.setTextColor(colours.ink)
            speed.text = navigator.speed?.toString() ?: "–"
            limit.text = navigator.limit?.let { (if (it.estimated) "≈" else "") + it.kmh } ?: ""
            // Grey for a limit worked out from the law, as on the sign in the app.
            ring.setStroke(dp(5), (if (navigator.limit?.estimated == true) 0xFF8A8F98 else 0xFFD32F2F).toInt())
            limit.textSize = if ((limit.text?.length ?: 0) > 2) 15f else 18f
            limit.visibility = if (navigator.limit == null) View.GONE else View.VISIBLE
            logo.visibility = if (navigator.limit == null) View.VISIBLE else View.GONE
            val notice = watcher.notice?.let(context::getString)
            val view = watcher.section
            section.visibility = if (view == null) View.GONE else View.VISIBLE
            if (view != null) {
                val (fill, ink) = when (view.state) {
                    SectionState.WITHIN -> SectionWithin.toArgb() to Color.WHITE
                    SectionState.FAST -> SectionFast.toArgb() to Color.BLACK
                    SectionState.OVER, SectionState.LOST -> SectionOver.toArgb() to Color.WHITE
                    SectionState.UNKNOWN -> colours.soft to colours.onSoft
                }
                section.background = rounded(fill, 20)
                for (label in listOf(sectionTitle, average, averageCaption, left, leftCaption)) label.setTextColor(ink)
                average.text = (if (view.partial && view.average != null) "~" else "") + (view.average?.toString() ?: "–")
                left.text = formatDistance(view.left)
                val advise = view.advise?.takeIf { view.state == SectionState.OVER }
                sectionTitle.text = advise?.let { "${context.getString(R.string.section_advise)} $it km/h" }
                    ?: context.getString(R.string.section_title)
            }
            val warning = watcher.warning
            val note = notice
                ?: warning?.let { "${formatDistance(it.distance)}  ${spotNameAndSource(context, it.spot)}" }
            line.text = note ?: ""
            line.visibility = if (note == null) View.GONE else View.VISIBLE
            val icon = warning?.takeIf { notice == null }
                ?.let { context.getDrawable(categoryIcon(categoryOf(it.spot.kind))) }
            line.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)

            // Rebuilt only when what they offer changes, so that a tap is not lost under the finger.
            val asked = watcher.ask
            val offer = Triple(asked?.id, expanded, navigator.dark)
            if (offer == drawn) return
            drawn = offer
            buttons.removeAllViews()
            if (asked != null) {
                buttons.addView(
                    text(16f, bold = true).apply {
                        text = "${context.getString(R.string.still_there)}\n${context.getString(kindLabel(asked.kind))}"
                        setTextColor(colours.ink)
                        maxWidth = dp(240)
                    },
                    spaced(10),
                )
                val answers = LinearLayout(context).apply {
                    addView(button(context.getString(R.string.there_gone), colours.soft, colours.onSoft) { watcher.answer(false) })
                    addView(
                        button(context.getString(R.string.there_yes), colours.strong, colours.onStrong) { watcher.answer(true) },
                        LinearLayout.LayoutParams(dp(112), dp(56)).apply { marginStart = dp(6) },
                    )
                }
                buttons.addView(answers, spaced(8))
            } else if (expanded) {
                // Side by side, each its category's shape, as on the report sheet.
                val row = LinearLayout(context)
                for ((kind, label) in quick) {
                    row.addView(
                        shortcut(kind, context.getString(label), colours.ink) {
                            watcher.current()?.let { watcher.report(kind, it, false) } ?: watcher.tooWeak()
                            expanded = false
                        },
                        LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                }
                buttons.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) })
            }
        }

        draw()
        windows.addView(panel, place)
        root = panel
        updating = scope.launch {
            while (navigator.driving || navigator.cruising) {
                // A new speed or limit is drawn at once; the rest is looked at twice a second.
                withTimeoutOrNull(500) {
                    snapshotFlow { Triple(navigator.speed, navigator.limit, navigator.colour) }.drop(1).first()
                }
                draw()
            }
            hide()
        }
    }

    /** A cross in a circle at the bottom of the screen, as the small window of a video has. */
    private fun showBin(): View {
        val cross = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = rounded(BIN, 32)
        }
        // Room around it to grow in.
        val target = FrameLayout(context).apply { addView(cross, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER)) }
        val place = WindowManager.LayoutParams(
            dp(96), dp(96), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(32)
        }
        windows.addView(target, place)
        target.alpha = 0f
        target.animate().alpha(1f).setDuration(150)
        return target
    }

    private fun hideBin() {
        bin?.let { windows.removeView(it) }
        bin = null
    }

    fun hide() {
        hideBin()
        updating?.cancel()
        root?.let { windows.removeView(it) }
        root = null
        expanded = false
    }
}
