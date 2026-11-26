package dev.dorki.tether

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Tether design system. Every color comes from the active [Theme], so switching a theme
 * is `Ui.apply(ctx)` + `recreate()`. Framework-only: GradientDrawables, no XML styles.
 */
object Ui {
    data class Theme(
        val id: String, val name: String, val blurb: String,
        val bg: Int, val bgTop: Int, val surface: Int, val surfaceHi: Int, val glass: Int,
        val stroke: Int, val strokeHi: Int, val accent: Int, val accentInk: Int,
        val userBub: Int, val userText: Int, val agentBub: Int, val toolBg: Int,
        val text: Int, val textDim: Int, val muted: Int, val good: Int, val bad: Int,
        val light: Boolean = false,
    )

    private fun c(s: String) = Color.parseColor(s)

    val THEMES = listOf(
        Theme("graphite", "Graphite", "Neutral dark grey, off-white text",
            c("#0E0E10"), c("#0E0E10"), c("#17171A"), c("#202024"), c("#F217171A"),
            c("#1CFFFFFF"), c("#2BFFFFFF"), c("#DAD6CE"), c("#111111"),
            c("#242428"), c("#EDEDED"), c("#00000000"), c("#141416"),
            c("#E4E4E6"), c("#A9A9AE"), c("#76767C"), c("#8DBE8D"), c("#DB7A6E")),
        Theme("gold", "Gold", "Ink black with a warm caduceus gold",
            c("#0A0D12"), c("#11151E"), c("#141A23"), c("#1B2330"), c("#B015202D"),
            c("#1AFFFFFF"), c("#2EFFFFFF"), c("#E6C068"), c("#1A1405"),
            c("#21324B"), c("#E8EDF4"), c("#151C27"), c("#0F141C"),
            c("#E8EDF4"), c("#AEB7C6"), c("#7D8798"), c("#63D493"), c("#E87E72")),
        Theme("noir", "Noir", "Pure monochrome, no color at all",
            c("#000000"), c("#0C0C0D"), c("#121213"), c("#1C1C1E"), c("#B0161618"),
            c("#1FFFFFFF"), c("#33FFFFFF"), c("#F2F2F2"), c("#000000"),
            c("#2A2A2D"), c("#F2F2F2"), c("#111112"), c("#0B0B0C"),
            c("#F2F2F2"), c("#B5B5B8"), c("#7A7A7F"), c("#D6D6D6"), c("#FF6B6B")),
        Theme("glass", "Liquid Glass", "Cool frosted blue, high transparency",
            c("#08101C"), c("#14243B"), c("#9A1A2A40"), c("#B0223652"), c("#8C1C2E48"),
            c("#26FFFFFF"), c("#40FFFFFF"), c("#8EC5FF"), c("#061221"),
            c("#CC2B4C76"), c("#EEF5FF"), c("#991A2A42"), c("#80101C2E"),
            c("#EEF5FF"), c("#B8C8DE"), c("#7F92AD"), c("#7EE0B5"), c("#FF8A80")),
        Theme("nord", "Nord", "Arctic, calm, low contrast",
            c("#2E3440"), c("#3B4252"), c("#3B4252"), c("#434C5E"), c("#C03B4252"),
            c("#1AFFFFFF"), c("#2EFFFFFF"), c("#88C0D0"), c("#2E3440"),
            c("#5E81AC"), c("#ECEFF4"), c("#3B4252"), c("#353B49"),
            c("#ECEFF4"), c("#D8DEE9"), c("#A3ABB9"), c("#A3BE8C"), c("#BF616A")),
        Theme("rose", "Rosé Pine", "Muted purples with a soft rose",
            c("#191724"), c("#1F1D2E"), c("#1F1D2E"), c("#26233A"), c("#C01F1D2E"),
            c("#1AFFFFFF"), c("#2EFFFFFF"), c("#EBBCBA"), c("#191724"),
            c("#31748F"), c("#E0DEF4"), c("#211F31"), c("#1C1A29"),
            c("#E0DEF4"), c("#C4C1DB"), c("#908CAA"), c("#9CCFD8"), c("#EB6F92")),
        Theme("amoled", "AMOLED Green", "True black, terminal green",
            c("#000000"), c("#000000"), c("#0A0A0A"), c("#141414"), c("#C00A0A0A"),
            c("#1AFFFFFF"), c("#2EFFFFFF"), c("#4ADE80"), c("#00140A"),
            c("#12301F"), c("#E6FFEF"), c("#0C0C0C"), c("#060606"),
            c("#E6F2EA"), c("#A9BDB0"), c("#6E8075"), c("#4ADE80"), c("#F87171")),
        Theme("paper", "Paper", "Light mode, warm off-white",
            c("#F5F3EE"), c("#FFFFFF"), c("#FFFFFF"), c("#EEEBE4"), c("#E6FFFFFF"),
            c("#1A000000"), c("#29000000"), c("#B8862B"), c("#FFFFFF"),
            c("#2F4A6B"), c("#FFFFFF"), c("#FFFFFF"), c("#EFECE5"),
            c("#1C1B19"), c("#4A4740"), c("#8A867C"), c("#2E9E5B"), c("#C2483B"), light = true),
    )

    var t: Theme = THEMES[0]
        private set
    var fontScale = 1f
        private set

    val BG get() = t.bg
    val BG_TOP get() = t.bgTop
    val SURFACE get() = t.surface
    val SURFACE_HI get() = t.surfaceHi
    val GLASS get() = t.glass
    val STROKE get() = t.stroke
    val STROKE_HI get() = t.strokeHi
    val ACCENT get() = t.accent
    val ACCENT_IN get() = t.accentInk
    val USER_BUB get() = t.userBub
    val USER_TEXT get() = t.userText
    val AGENT_BUB get() = t.agentBub
    val TOOL_BG get() = t.toolBg
    val TEXT get() = t.text
    val TEXT_DIM get() = t.textDim
    val MUTED get() = t.muted
    val GOOD get() = t.good
    val BAD get() = t.bad

    fun theme(id: String) = THEMES.firstOrNull { it.id == id } ?: THEMES[0]

    /** Load saved theme + text size. Call at the top of every Activity.onCreate. */
    fun apply(ctx: Context) {
        t = theme(Prefs.theme(ctx))
        fontScale = when (Prefs.textSize(ctx)) { "small" -> 0.9f; "large" -> 1.12f; else -> 1f }
    }

    /** Status/nav bar icon colors + optional screenshot blocking. */
    fun styleWindow(a: Activity) {
        a.window.decorView.setBackgroundColor(BG)
        a.window.insetsController?.let {
            val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            it.setSystemBarsAppearance(if (t.light) flags else 0, flags)
        }
        if (Prefs.secureScreen(a)) a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

    fun TextView.size(sp: Float) = setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * fontScale)

    fun rect(fill: Int, radiusPx: Float, strokeColor: Int = 0, strokePx: Int = 0) =
        GradientDrawable().apply {
            setColor(fill); cornerRadius = radiusPx
            if (strokeColor != 0 && strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** Per-corner radii (TL, TR, BR, BL) for chat bubbles. */
    fun bubbleBg(fill: Int, tl: Float, tr: Float, br: Float, bl: Float,
                 strokeColor: Int = 0, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
        if (strokeColor != 0 && strokePx > 0) setStroke(strokePx, strokeColor)
    }

    fun circle(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    fun screenGradient() = GradientDrawable().apply { setColor(BG) }

    fun tint(c: Int): ColorStateList = ColorStateList.valueOf(c)

    val SANS: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    fun Context.label(text: CharSequence, sp: Float = 15f, color: Int = TEXT, face: Typeface = SANS) =
        TextView(this).apply { this.text = text; setTextColor(color); size(sp); typeface = face }

    fun Context.accentButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; isAllCaps = false; setTextColor(ACCENT_IN); size(16f); typeface = MEDIUM
        gravity = Gravity.CENTER; setPadding(dp(20), dp(14), dp(20), dp(14))
        background = rect(ACCENT, dpf(10f)); isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    fun Context.ghostButton(label: String, color: Int = TEXT_DIM, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label; isAllCaps = false; setTextColor(color); size(15f); typeface = MEDIUM
            gravity = Gravity.CENTER; setPadding(dp(18), dp(12), dp(18), dp(12))
            background = rect(Color.TRANSPARENT, dpf(10f), STROKE_HI, dp(1))
            isClickable = true; isFocusable = true; setOnClickListener { onClick() }
        }

    /** Square icon button: glyph inside a bordered surface. */
    fun Context.iconButton(glyph: String, desc: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = glyph; contentDescription = desc; setTextColor(TEXT_DIM); size(14f); typeface = MEDIUM
            gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(2) }
            setOnClickListener { onClick() }
        }
}
