package dev.dorki.tether

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.dorki.tether.Ui.dp
import dev.dorki.tether.Ui.label

/** Every setting gets a title and one plain line saying what it does. */
class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.apply(this); Ui.styleWindow(this)
        build()
    }

    private fun build() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(30)) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(12), dp(8), dp(8)) }
        bar.addView(label("Settings", 19f, Ui.TEXT, Ui.MEDIUM), LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(label("Done", 14f, Ui.TEXT_DIM, Ui.MEDIUM).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { finish() } })

        val h = Prefs.host(this)
        section(col, "Your PC")
        row(col, h?.name ?: "Not paired",
            if (h == null) "Run /rc on your PC and scan the code." else
                listOfNotNull(h.lan.takeIf { it.isNotEmpty() }?.let { "home Wi-Fi $it" },
                    h.ts.takeIf { it.isNotEmpty() }?.let { "Tailscale $it" }).joinToString("  ·  "))
        val conn = rowBase("Connection", connText())
        col.addView(conn)
        connLine = conn.getChildAt(1) as TextView
        action(col, "Pair again", "Scan a new code from /rc. Use this after /rc repair or a new PC. Your current pairing stays until the new one works.") {
            startActivity(Intent(this, MainActivity::class.java).putExtra("scan", true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish()
        }
        action(col, "Forget this PC", "Remove the pairing from this phone. The PC keeps working as normal.", danger = true) {
            Sheet.confirm(this, "Forget ${h?.name ?: "PC"}?", "You'll need to scan a code from /rc to connect again.",
                "Forget", danger = true) {
                Prefs.unpair(this); Link.stop(); stopService(Intent(this, LinkService::class.java))
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish()
            }
        }

        section(col, "Notifications")
        toggle(col, "Approvals and questions", "Alert me when Hermes is waiting on me.",
            Prefs.notifyApprovals(this)) { Prefs.setNotifyApprovals(this, it) }
        toggle(col, "Finished replies", "Alert me when Hermes finishes a turn I'm not looking at.",
            Prefs.notifyDone(this)) { Prefs.setNotifyDone(this, it) }
        toggle(col, "Stay connected in the background", "Keeps a quiet notification so alerts arrive while the app is closed. Off means alerts only while the app is open.",
            Prefs.stayConnected(this)) {
            Prefs.setStayConnected(this, it)
            if (it) LinkService.ensure(this) else stopService(Intent(this, LinkService::class.java))
        }

        section(col, "Look")
        choice(col, "Theme", "Colors for the whole app.", Ui.THEMES.map { Triple(it.id, it.name, it.blurb) }, Prefs.theme(this)) {
            Prefs.setTheme(this, it); recreate()
        }
        choice(col, "Text size", "Size of messages and labels.",
            listOf(Triple("small", "Small", ""), Triple("normal", "Normal", ""), Triple("large", "Large", "")), Prefs.textSize(this)) {
            Prefs.setTextSize(this, it); recreate()
        }
        toggle(col, "Show tool calls", "Show each command and file action as a small log line in the chat.",
            Prefs.showTools(this)) { Prefs.setShowTools(this, it) }
        toggle(col, "Hide from screenshots", "Blocks screenshots and the recent-apps preview.",
            Prefs.secureScreen(this)) { Prefs.setSecureScreen(this, it); recreate() }

        section(col, "About")
        row(col, "Tether 0.1", "Remote control for Hermes sessions on your PC. Talks only to your own PC.")

        // title bar stays put; only the settings scroll
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; background = Ui.screenGradient()
            addView(bar)
            addView(View(this@SettingsActivity).apply { setBackgroundColor(Ui.STROKE) }, LinearLayout.LayoutParams(-1, 1))
            addView(ScrollView(this@SettingsActivity).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private var connLine: TextView? = null
    private val onState: () -> Unit = { connLine?.text = connText() }
    override fun onResume() { super.onResume(); Link.watch(onState); onState() }
    override fun onPause() { Link.unwatch(onState); super.onPause() }

    private fun connText() = when (Link.state) {
        Link.State.ONLINE -> "Connected over ${Link.route}"
        Link.State.CONNECTING -> "Connecting…"
        Link.State.UNPAIRED -> "Not paired"
        Link.State.OFFLINE -> "Can't reach it right now" + (if (Link.lastError.isNotEmpty()) " (${Link.lastError})" else "")
    }

    private fun section(col: LinearLayout, name: String) {
        col.addView(label(name, 13f, Ui.ACCENT, Ui.MEDIUM).apply { setPadding(dp(18), dp(22), dp(18), dp(6)) })
    }

    private fun rowBase(title: String, desc: String, color: Int = Ui.TEXT): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(12), dp(18), dp(12))
            addView(label(title, 16f, color))
            if (desc.isNotEmpty()) addView(label(desc, 13f, Ui.MUTED).apply { setPadding(0, dp(3), 0, 0); setLineSpacing(0f, 1.15f) })
        }

    private fun row(col: LinearLayout, title: String, desc: String) = col.addView(rowBase(title, desc))

    private fun action(col: LinearLayout, title: String, desc: String, danger: Boolean = false, fn: () -> Unit) =
        col.addView(rowBase(title, desc, if (danger) Ui.BAD else Ui.TEXT).apply { isClickable = true; setOnClickListener { fn() } })

    private fun toggle(col: LinearLayout, title: String, desc: String, on: Boolean, fn: (Boolean) -> Unit) {
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val text = rowBase(title, desc)
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(this).apply {
            isChecked = on; setPadding(0, 0, dp(18), 0)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(Ui.ACCENT, Ui.MUTED))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(Ui.ACCENT and 0x00FFFFFF or 0x66000000, Ui.STROKE_HI))
            setOnCheckedChangeListener { _, v -> fn(v) }
        }
        line.addView(sw)
        line.setOnClickListener { sw.toggle() }
        col.addView(line)
    }

    private fun choice(col: LinearLayout, title: String, desc: String, opts: List<Triple<String, String, String>>, cur: String, fn: (String) -> Unit) {
        val v = rowBase(title, desc)
        v.addView(label(opts.firstOrNull { it.first == cur }?.second ?: cur, 14f, Ui.ACCENT).apply { setPadding(0, dp(4), 0, 0) })
        v.isClickable = true
        v.setOnClickListener { Sheet.choose(this, title, opts, cur) { if (it != cur) fn(it) } }
        col.addView(v)
    }

    @Suppress("unused") private val keep = View.GONE
}
