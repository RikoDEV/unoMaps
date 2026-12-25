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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.graphics.shapes.toPath
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.SectionState
import uniffi.unomaps_core.categoryOf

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

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun rounded(colour: Int, radius: Int = 28) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(radius).toFloat()
    }

    /** The colours of AppTheme that the bubble needs. */
    private class Palette(val card: Int, val ink: Int, val soft: Int, val onSoft: Int, val strong: Int, val onStrong: Int)

    private fun palette() = if (navigator.dark) {
        Palette(0xFF1F2423.toInt(), 0xFFE0E3E1.toInt(), 0xFF334B46.toInt(), 0xFFCCE8E1.toInt(), 0xFF5DDBC6.toInt(), 0xFF00382F.toInt())
    } else {
        Palette(Color.WHITE, 0xFF191C1B.toInt(), 0xFFCCE8E1.toInt(), 0xFF05201B.toInt(), 0xFF006B5C.toInt(), Color.WHITE)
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
        val limit = text(18f, bold = true).apply {
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(5), 0xFFD32F2F.toInt())
            }
        }
        val numbers = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(speed)
            addView(unit)
        }
        // The speed pill of the app: sign and speed, filled amber or red over the limit.
        val face = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(limit, LinearLayout.LayoutParams(dp(44), dp(44)))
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
            addView(face)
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
        face.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    touched = event.rawX to event.rawY
                    from = place.x to place.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touched.first
                    val dy = event.rawY - touched.second
                    val slop = ViewConfiguration.get(context).scaledTouchSlop
                    if (moved || abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        place.x = from.first + dx.toInt()
                        place.y = from.second + dy.toInt()
                        windows.updateViewLayout(panel, place)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) expanded = !expanded
            }
            true
        }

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
            limit.visibility = if (navigator.limit == null) View.GONE else View.VISIBLE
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
                delay(500)
                draw()
            }
            hide()
        }
    }

    fun hide() {
        updating?.cancel()
        root?.let { windows.removeView(it) }
        root = null
        expanded = false
    }
}
