package dev.dorki.tether

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator
import dev.dorki.tether.Ui.accentButton
import dev.dorki.tether.Ui.dp
import dev.dorki.tether.Ui.dpf
import dev.dorki.tether.Ui.ghostButton
import dev.dorki.tether.Ui.label
import dev.dorki.tether.Ui.size
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

/**
 * One activity, three screens: pairing, the session list, and a live session.
 * Everything is a plain view tree built in code (see Ui.kt for the look).
 */
class MainActivity : Activity() {
    companion object {
        @Volatile var visible = false
        const val REQ_FILES = 41
        const val REQ_VOICE = 42
    }

    private enum class Screen { PAIR, LIST, CHAT }
    private var screen = Screen.LIST
    private var themeKey = ""

    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var statusView: TextView
    private lateinit var actions: LinearLayout
    private lateinit var body: FrameLayout

    // chat screen state
    private var sid = ""
    private var sessionTitle = ""
    private var busy = false
    private var pendingOpen = ""
    private var sharedFiles: List<android.net.Uri> = emptyList()
    private var sharedText = ""
    private var messages: LinearLayout? = null
    private var scroll: ScrollView? = null
    private var composer: EditText? = null
    private var sendBtn: TextView? = null
    private var workingLine: TextView? = null
    private var stream: TextView? = null          // assistant text being streamed right now
    private var streamText = StringBuilder()
    private val toolRows = HashMap<String, LinearLayout>()
    private val promptCards = HashMap<String, View>()
    private val uploads = mutableListOf<Upload>()
    private var chips: LinearLayout? = null
    private var listTitles = HashMap<String, String>()
    private var allRows = JSONArray()
    private var recentRows = JSONArray()
    private var linkBanner: TextView? = null
    private var quickRow: LinearLayout? = null
    private var search = ""

    private val onEvent: (JSONObject) -> Unit = { handle(it) }
    private val onState: () -> Unit = { renderStatus() }

    // ── lifecycle ─────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.apply(this); Ui.styleWindow(this)
        themeKey = Prefs.theme(this) + Prefs.textSize(this)
        LinkService.channels(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        buildShell()
        Link.listen(onEvent); Link.watch(onState)
        intake(intent)
        if (Prefs.host(this) == null) showPair() else {
            LinkService.ensure(this)
            val target = pendingOpen.ifEmpty { "" }
            if (target.isEmpty()) showList() else openSession(target)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intake(intent)
        if (Prefs.host(this) != null) {
            LinkService.ensure(this)
            if (pendingOpen.isNotEmpty()) openSession(pendingOpen) else if (screen == Screen.PAIR) showList()
        }
    }

    override fun onResume() {
        super.onResume(); visible = true
        if (themeKey != Prefs.theme(this) + Prefs.textSize(this)) { recreate(); return }
        Ui.styleWindow(this)
        if (Prefs.host(this) != null) { LinkService.ensure(this); Link.reconnectNow() }
        else if (screen != Screen.PAIR) showPair()
        renderStatus()
    }

    override fun onPause() { super.onPause(); visible = false }

    override fun onDestroy() { Link.unlisten(onEvent); Link.unwatch(onState); super.onDestroy() }

    @Deprecated("plain Activity back handling")
    override fun onBackPressed() {
        if (screen == Screen.CHAT) showList() else super.onBackPressed()
    }

    /** A pairing link (deep link) or a notification tap that names a session. */
    private fun intake(i: Intent?) {
        i ?: return
        i.data?.toString()?.let { link ->
            val s = Prefs.pair(this, link)
            if (s != null) { Link.stop(); pendingOpen = s; toast("Paired with ${Prefs.host(this)?.name}") }
        }
        i.getStringExtra("session")?.takeIf { it.isNotEmpty() }?.let { pendingOpen = it }
        if (i.getBooleanExtra("scan", false)) { i.removeExtra("scan"); root.post { scan() } }
        if (i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = mutableListOf<android.net.Uri>()
            @Suppress("DEPRECATION") (i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))?.let { list += it }
            @Suppress("DEPRECATION") i.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { list += it }
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedText = it }
            sharedFiles = list
            i.action = Intent.ACTION_MAIN
        }
        i.data = null; i.removeExtra("session")
    }

    @Deprecated("plain Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILES && resultCode == RESULT_OK && data != null) {
            val list = mutableListOf<android.net.Uri>()
            data.clipData?.let { cd -> for (i in 0 until cd.itemCount) list += cd.getItemAt(i).uri }
            if (list.isEmpty()) data.data?.let { list += it }
            addFiles(list); return
        }
        if (requestCode == REQ_VOICE) {
            if (resultCode == RESULT_OK) data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.let { t ->
                    val c = composer ?: return
                    c.setText(listOf(c.text.toString().trim(), t).filter { it.isNotEmpty() }.joinToString(" "))
                    c.setSelection(c.text.length)
                }
            return
        }
        val r = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (r != null) {
            val text = r.contents ?: return
            val s = Prefs.pair(this, text)
            if (s == null) toast("That isn't a pairing code from /rc.")
            else { Link.stop(); LinkService.ensure(this); if (s.isNotEmpty()) openSession(s) else showList() }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    // ── shell ─────────────────────────────────────────────────────────────────────

    private lateinit var subView: TextView

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; background = Ui.screenGradient()
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(10), dp(10))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleView = label("", 21f, Ui.TEXT, Ui.MEDIUM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        subView = label("", 12.5f, Ui.MUTED).apply { typeface = Typeface.MONOSPACE; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        statusView = label("", 11.5f, Ui.MUTED, Ui.MEDIUM).apply {
            typeface = Typeface.MONOSPACE; setPadding(dp(9), dp(4), dp(10), dp(4))
        }
        val statusRow = LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(statusView) }
        titles.addView(titleView); titles.addView(subView); titles.addView(statusRow)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(actions)
        root.addView(bar)
        root.addView(View(this).apply { setBackgroundColor(Ui.STROKE) }, LinearLayout.LayoutParams(-1, 1))
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun setSub(text: String) { subView.text = text; subView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }

    /** Header buttons: quiet bordered pills; the first one can be the primary (filled) action. */
    private fun setActions(vararg items: Pair<String, () -> Unit>, primary: String? = null) {
        actions.removeAllViews()
        for ((name, fn) in items) {
            val main = name == primary
            actions.addView(label(name, 13.5f, if (main) Ui.ACCENT_IN else Ui.TEXT, Ui.MEDIUM).apply {
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = if (main) Ui.rect(Ui.ACCENT, dpf(9f)) else Ui.rect(Color.TRANSPARENT, dpf(9f), Ui.STROKE_HI, dp(1))
                setOnClickListener { fn() }
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        }
    }

    private fun renderStatus() {
        if (!::statusView.isInitialized) return
        val host = Prefs.host(this)?.name ?: ""
        val online = Link.state == Link.State.ONLINE
        statusView.text = when (Link.state) {
            Link.State.ONLINE -> if (screen == Screen.LIST) "● ${Link.route}" else "● $host · ${Link.route}"
            Link.State.CONNECTING -> "○ connecting to $host"
            Link.State.UNPAIRED -> "○ not paired"
            Link.State.OFFLINE -> "○ $host offline"
        }
        statusView.setTextColor(if (online) Ui.GOOD else Ui.MUTED)
        statusView.background = Ui.rect(if (online) (Ui.GOOD and 0x00FFFFFF or 0x1F000000) else Ui.SURFACE, dpf(20f),
            if (online) (Ui.GOOD and 0x00FFFFFF or 0x40000000) else Ui.STROKE, dp(1))
        linkBanner?.let { b ->
            val down = screen == Screen.CHAT && Link.state != Link.State.ONLINE && Link.state != Link.State.UNPAIRED
            b.visibility = if (down) View.VISIBLE else View.GONE
            b.text = if (Link.state == Link.State.CONNECTING) "Reconnecting to $host…  you'll catch up on anything you missed"
                     else "Can't reach $host right now. Tap to try again."
        }
        if (Link.state == Link.State.ONLINE) when (screen) {
            Screen.LIST -> { Link.send("list"); Link.send("recent") }
            Screen.CHAT -> if (sid.isNotEmpty()) Link.send("open", "session_id" to sid)
            else -> {}
        }
        sendBtn?.let { refreshSend() }
    }

    // ── pairing ───────────────────────────────────────────────────────────────────

    private fun showPair() {
        screen = Screen.PAIR; messages = null
        titleView.text = "Tether"; setSub("remote control for Hermes"); setActions()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(26), dp(20), dp(24)) }
        col.addView(label("Pair with your PC", 24f, Ui.TEXT, Ui.MEDIUM))
        col.addView(label("Three steps, once.", 15f, Ui.TEXT_DIM).apply { setPadding(0, dp(6), 0, dp(18)) })
        val steps = listOf(
            "Open Hermes on your PC" to "Any terminal session works.",
            "Type /rc" to "A pairing code pops up on the left of your screen.",
            "Scan it here" to "This phone joins that session live.")
        steps.forEachIndexed { i, (t, d) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), dp(14), dp(14), dp(14))
                background = Ui.rect(Ui.SURFACE, dpf(12f), Ui.STROKE, dp(1))
            }
            card.addView(label("${i + 1}", 13f, Ui.ACCENT, Ui.MEDIUM).apply {
                typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER
                background = Ui.rect(Color.TRANSPARENT, dpf(8f), Ui.STROKE_HI, dp(1))
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(14) })
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(t, 15.5f, Ui.TEXT, Ui.MEDIUM))
                addView(label(d, 13f, Ui.MUTED).apply { setPadding(0, dp(3), 0, 0) })
            })
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        col.addView(space(10))
        col.addView(accentButton("Scan pairing code") { scan() })
        col.addView(space(10))
        col.addView(ghostButton("Paste pairing link") { pasteLink() })
        col.addView(label("Home Wi-Fi first, Tailscale when you're out. Encrypted, and locked to your PC's certificate.",
            12.5f, Ui.MUTED).apply { setPadding(dp(2), dp(20), dp(2), 0); setLineSpacing(0f, 1.2f) })
        body.removeAllViews(); body.addView(ScrollView(this).apply { addView(col) })
        renderStatus()
    }

    private fun scan() {
        IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Scan the code /rc shows on your PC").setBeepEnabled(false).setOrientationLocked(false)
            .initiateScan()
    }

    private fun pasteLink() {
        val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val pre = clip?.getItemAt(0)?.text?.toString()?.takeIf { it.startsWith("hermesrc://") } ?: ""
        Sheet.input(this, "Pairing link", "hermesrc://pair?…", pre, "Pair", mono = true) { text ->
            val s = Prefs.pair(this, text)
            if (s == null) toast("That link isn't from /rc.")
            else { Link.stop(); LinkService.ensure(this); if (s.isNotEmpty()) openSession(s) else showList() }
        }
    }

    // ── session list ──────────────────────────────────────────────────────────────

    private var listCol: LinearLayout? = null

    private fun showList() {
        screen = Screen.LIST; sid = ""; Link.openSession = ""; messages = null; sendBtn = null; composer = null
        linkBanner = null; quickRow = null
        titleView.text = Prefs.host(this)?.name ?: "Sessions"
        setSub("open sessions")
        setActions("Settings" to { startActivity(Intent(this, SettingsActivity::class.java)) },
            "New" to { newSession() }, primary = "New")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(28)) }
        listCol = col
        col.addView(emptyCard(if (Link.state == Link.State.ONLINE) "Loading…" else "Waiting for your PC…", ""))
        body.removeAllViews(); body.addView(ScrollView(this).apply { addView(col) })
        hideKeyboard()
        Link.send("list"); Link.send("recent")
    }

    private fun emptyCard(title: String, detail: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), dp(18))
        background = Ui.rect(Ui.SURFACE, dpf(12f), Ui.STROKE, dp(1))
        addView(label(title, 15f, Ui.TEXT_DIM, Ui.MEDIUM))
        if (detail.isNotEmpty()) addView(label(detail, 13f, Ui.MUTED).apply { setPadding(0, dp(6), 0, 0); setLineSpacing(0f, 1.2f) })
    }

    private fun renderSessions(rows: JSONArray) {
        allRows = rows
        for (i in 0 until rows.length()) rows.getJSONObject(i).let { listTitles[it.getString("id")] = it.optString("title") }
        val col = listCol ?: return
        if (screen != Screen.LIST) return
        col.removeAllViews()
        if (rows.length() == 0) {
            col.addView(emptyCard("No sessions open on ${Prefs.host(this)?.name ?: "your PC"}",
                "Start Hermes on the PC, tap New, or pick up an earlier one below."))
            renderRecent(col)
            return
        }
        if (sharedFiles.isNotEmpty() || sharedText.isNotEmpty())
            col.addView(label("Pick a session to send what you shared.", 13.5f, Ui.ACCENT).apply { setPadding(dp(4), 0, 0, dp(10)) })
        val sorted = (0 until rows.length()).map { rows.getJSONObject(it) }
            .sortedWith(compareByDescending<JSONObject> { it.optString("status") == "working" }
                .thenByDescending { it.optDouble("last_active", 0.0) })
        for (r in sorted) {
            val id = r.getString("id")
            val working = r.optString("status") == "working"
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(15), dp(14), dp(15))
                background = Ui.rect(Ui.SURFACE, dpf(12f), if (working) Ui.STROKE_HI else Ui.STROKE, dp(1))
                isClickable = true; setOnClickListener { openSession(id) }
            }
            card.addView(View(this).apply { background = Ui.circle(if (working) Ui.GOOD else Ui.STROKE_HI) },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(14) })
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(label(r.optString("title").ifEmpty { "Untitled" }, 16f, Ui.TEXT, Ui.MEDIUM).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val meta = buildList {
                add(if (working) "working now" else ago(r.optDouble("last_active", r.optDouble("started_at", 0.0))))
                r.optString("model").takeIf { it.isNotEmpty() }?.let { add(shortModel(it)) }
                add("${r.optInt("messages")} msgs")
            }.joinToString(" · ")
            text.addView(label(meta, 12f, if (working) Ui.GOOD else Ui.MUTED).apply { typeface = Typeface.MONOSPACE; setPadding(0, dp(5), 0, 0) })
            card.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(label("›", 20f, Ui.MUTED).apply { setPadding(dp(10), 0, 0, 0) })
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        renderRecent(col)
    }

    /** Saved sessions that aren't open anywhere: quieter rows under the open ones. */
    private fun renderRecent(col: LinearLayout) {
        if (recentRows.length() == 0) return
        col.addView(label("EARLIER", 11.5f, Ui.MUTED, Ui.MEDIUM).apply {
            typeface = Typeface.MONOSPACE; letterSpacing = 0.08f; setPadding(dp(4), dp(14), 0, dp(8))
        })
        for (i in 0 until recentRows.length()) {
            val r = recentRows.getJSONObject(i)
            val id = r.getString("id")
            listTitles[id] = r.optString("title")
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(11), dp(14), dp(11))
                background = Ui.rect(Color.TRANSPARENT, dpf(10f), Ui.STROKE, dp(1))
                isClickable = true; setOnClickListener { openSession(id) }
            }
            row.addView(label(r.optString("title").ifEmpty { "Untitled" }, 14.5f, Ui.TEXT_DIM, Ui.MEDIUM).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val meta = listOfNotNull(ago(r.optDouble("started_at", 0.0)).takeIf { it.isNotEmpty() },
                r.optString("model").takeIf { it.isNotEmpty() }?.let { shortModel(it) }, "${r.optInt("messages")} msgs").joinToString(" · ")
            row.addView(label(meta, 11.5f, Ui.MUTED).apply { typeface = Typeface.MONOSPACE; setPadding(0, dp(3), 0, 0) })
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    /** claude-opus-5-5 -> opus 5.5 */
    private fun shortModel(m: String) = m.removePrefix("claude-").replace(Regex("-(\\d+)-(\\d+)$"), " $1.$2")

    /** "just now", "4 min ago", "2 hours ago", "yesterday", "3 days ago". */
    private fun ago(ts: Double): String {
        if (ts <= 0) return ""
        val s = (System.currentTimeMillis() / 1000.0 - ts).toLong().coerceAtLeast(0)
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 7200 -> "1 hour ago"
            s < 86400 -> "${s / 3600} hours ago"
            s < 172800 -> "yesterday"
            else -> "${s / 86400} days ago"
        }
    }

    private fun newSession() {
        if (!Link.send("new")) { toast("Not connected to your PC yet."); return }
        startChat("", "New session")
    }

    // ── live session ──────────────────────────────────────────────────────────────

    private fun openSession(id: String) {
        pendingOpen = ""
        startChat(id, listTitles[id]?.takeIf { it.isNotEmpty() } ?: "Opening…")
        Link.send("open", "session_id" to id)
    }

    private fun startChat(id: String, title: String) {
        screen = Screen.CHAT; sid = id; Link.openSession = id; sessionTitle = title; busy = false
        titleView.text = title; setSub("")
        setActions("Sessions" to { showList() })
        toolRows.clear(); promptCards.clear(); stream = null; streamText.clear()

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sc = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val msgs = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(14)) }
        sc.addView(msgs)
        wrap.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        workingLine = label("", 12.5f, Ui.TEXT_DIM).apply {
            typeface = Typeface.MONOSPACE; setPadding(dp(20), dp(4), dp(20), dp(6)); visibility = View.GONE
        }
        wrap.addView(workingLine)
        linkBanner = label("", 12.5f, Ui.TEXT_DIM).apply {
            setPadding(dp(14), dp(9), dp(14), dp(9)); visibility = View.GONE
            background = Ui.rect(Ui.SURFACE_HI, dpf(10f), Ui.STROKE_HI, dp(1))
            setOnClickListener { Link.reconnectNow() }
            if (Link.state == Link.State.CONNECTING || Link.state == Link.State.OFFLINE) {
                visibility = View.VISIBLE; text = "Reconnecting to ${Prefs.host(this@MainActivity)?.name ?: "your PC"}…"
            }
        }
        wrap.addView(linkBanner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), 0, dp(10), dp(6)) })
        val qs = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = false }
        quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), dp(6)) }
        qs.addView(quickRow)
        wrap.addView(qs)
        renderQuick()

        // composer: one rounded panel holding files, the text box and the tool row
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Ui.rect(Ui.SURFACE, dpf(16f), Ui.STROKE_HI, dp(1))
        }
        chips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        panel.addView(chips)
        val input = EditText(this).apply {
            background = null; hint = "Message Hermes"; setHintTextColor(Ui.MUTED); setTextColor(Ui.TEXT); size(16f)
            setPadding(dp(12), dp(10), dp(12), dp(6))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_ACTION_SEND; maxLines = 6; setHorizontallyScrolling(false)
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_SEND || (e?.keyCode == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN)) {
                    submit(); true
                } else false
            }
        }
        panel.addView(input, LinearLayout.LayoutParams(-1, -2))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(4), 0, 0) }
        row.addView(smallAction("Attach") { pickFiles() })
        row.addView(smallAction("Photo") { pickMedia() })
        row.addView(smallAction("Voice") { dictate() })
        row.addView(smallAction("/") { showCommands() })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val send = label("Send", 14.5f, Ui.ACCENT_IN, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER; setPadding(dp(18), dp(9), dp(18), dp(9))
            background = Ui.rect(Ui.ACCENT, dpf(11f))
            setOnClickListener { if (busy && input.text.isBlank()) stop() else submit() }
        }
        row.addView(send)
        panel.addView(row)
        wrap.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), dp(2), dp(10), dp(10)) })

        messages = msgs; scroll = sc; composer = input; sendBtn = send
        if (sharedText.isNotEmpty()) { input.setText(sharedText); sharedText = "" }
        if (sharedFiles.isNotEmpty()) { val f = sharedFiles; sharedFiles = emptyList(); addFiles(f) }
        renderChips()
        body.removeAllViews(); body.addView(wrap)
        refreshSend()
    }

    /** One-tap messages. Tap sends it, long-press to remove, + to add your own. */
    private fun renderQuick() {
        val row = quickRow ?: return
        row.removeAllViews()
        fun chip(text: String, dim: Boolean, click: () -> Unit, long: (() -> Unit)?) = label(text, 13f, if (dim) Ui.MUTED else Ui.TEXT_DIM, Ui.MEDIUM).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = Ui.rect(Ui.SURFACE, dpf(20f), Ui.STROKE, dp(1))
            setOnClickListener { click() }
            long?.let { l -> setOnLongClickListener { l(); true } }
        }.also { row.addView(it, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }) }
        for (q in Prefs.quick(this)) chip(q, false, {
            if (sid.isEmpty()) toast("Still opening the session…")
            else if (!Link.send("send", "text" to q, "files" to JSONArray())) toast("Not connected to your PC.")
        }) {
            Sheet.confirm(this, "Remove \"$q\"?", "It comes off your quick buttons.", "Remove", danger = true) {
                Prefs.setQuick(this, Prefs.quick(this) - q); renderQuick()
            }
        }
        chip("+", true, {
            Sheet.input(this, "New quick button", "What it sends, e.g. Back it up", "", "Add") { t ->
                val v = t.trim()
                if (v.isNotEmpty()) { Prefs.setQuick(this, Prefs.quick(this).filter { it != v } + v); renderQuick() }
            }
        }, null)
    }

    private fun submit() {
        val text = composer?.text?.toString()?.trim().orEmpty()
        if (uploads.any { !it.done && it.failed.isEmpty() }) { toast("Wait for the files to finish sending."); return }
        val ready = uploads.filter { it.done }
        if (text.isEmpty() && ready.isEmpty()) return
        if (sid.isEmpty()) { toast("Still opening the session…"); return }
        val files = JSONArray().apply { ready.forEach { put(it.id) } }
        if (!Link.send("send", "text" to text, "files" to files)) { toast("Not connected to your PC."); return }
        composer?.setText(""); uploads.clear(); renderChips()
    }

    // ── attachments, voice, commands ─────────────────────────────────────────────

    private fun smallAction(name: String, fn: () -> Unit) = label(name, 13f, Ui.TEXT_DIM, Ui.MEDIUM).apply {
        setPadding(dp(11), dp(7), dp(11), dp(7)); gravity = Gravity.CENTER
        background = Ui.rect(Color.TRANSPARENT, dpf(9f), Ui.STROKE, dp(1))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
        setOnClickListener { fn() }
    }

    private fun pickFiles() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }, REQ_FILES)
    }

    private fun pickMedia() {
        startActivityForResult(Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).apply {
            putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 20)
        }, REQ_FILES)
    }

    private fun dictate() {
        try {
            startActivityForResult(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Talk to Hermes")
            }, REQ_VOICE)
        } catch (e: Exception) { toast("No speech recognizer on this phone.") }
    }

    private fun addFiles(list: List<android.net.Uri>) {
        for (u in list) {
            val up = Upload.from(this, u)
            uploads += up
            Thread { up.run(this) { runOnUiThread { renderChips() } } }.start()
        }
        renderChips()
    }

    private fun renderChips() {
        val c = chips ?: return
        c.removeAllViews()
        for (u in uploads.toList()) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(6), dp(8))
                background = Ui.rect(Ui.SURFACE_HI, dpf(10f), Ui.STROKE, dp(1))
            }
            val pct = if (u.size > 0) (u.sent * 100 / u.size).toInt() else 0
            val state = when {
                u.failed.isNotEmpty() -> "failed: ${u.failed}"
                u.done -> "ready · ${Upload.human(u.size)}"
                else -> "sending $pct% of ${Upload.human(u.size)}"
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("${u.kind}  ${u.name}", 13.5f, Ui.TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                addView(label(state, 12f, if (u.failed.isNotEmpty()) Ui.BAD else Ui.MUTED).apply { typeface = Typeface.MONOSPACE })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("Remove", 12.5f, Ui.TEXT_DIM).apply {
                setPadding(dp(10), dp(6), dp(8), dp(6)); setOnClickListener { u.cancelled = true; uploads.remove(u); renderChips() }
            })
            c.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
    }

    private fun showCommands() {
        val cmds = listOf(
            "/model" to "Show or switch the model", "/compress" to "Shrink the conversation to save context",
            "/usage" to "Tokens and cost so far", "/title" to "Rename this session",
            "/yolo" to "Toggle auto-approve for this session", "/undo" to "Remove the last exchange",
            "/retry" to "Run the last message again", "/help" to "Every command Hermes knows")
        Sheet.choose(this, "Commands", cmds.map { Triple(it.first, it.first, it.second) }, null) { cmd ->
            composer?.setText("$cmd "); composer?.setSelection(composer?.text?.length ?: 0)
            composer?.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(composer, 0)
        }
    }

    private fun stop() {
        Link.send("stop"); setWorking("stopping…"); stopRequested = true
    }

    private fun refreshSend() {
        val b = sendBtn ?: return
        val stopMode = busy && composer?.text.isNullOrBlank()
        b.text = if (stopMode) "Stop" else "Send"
        b.background = Ui.rect(if (stopMode) Ui.SURFACE_HI else Ui.ACCENT, dpf(10f), if (stopMode) Ui.STROKE_HI else 0, if (stopMode) dp(1) else 0)
        b.setTextColor(if (stopMode) Ui.TEXT else Ui.ACCENT_IN)
        composer?.let { c ->
            if (c.tag == null) { c.tag = 1; c.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { refreshSend() }
            }) }
        }
    }

    private var stopRequested = false

    private fun setWorking(text: String) {
        val w = workingLine ?: return
        w.tag = text.trimEnd('…', '.'); if (text.isEmpty()) w.text = "" else w.text = w.tag as String
    }
    private var dots = 0
    private val ticker = object : Runnable {
        override fun run() {
            val w = workingLine ?: return
            if (busy) {
                dots = (dots + 1) % 4
                val base = (w.tag as? String) ?: "working"
                w.text = base + ".".repeat(dots)
                w.postDelayed(this, 420)
            }
        }
    }

    private fun setBusy(on: Boolean) {
        if (busy && !on && stopRequested) { stopRequested = false; addNote("Stopped.") }
        val was = busy
        busy = on
        workingLine?.apply {
            visibility = if (on) View.VISIBLE else View.GONE
            if (on && (tag as? String).isNullOrEmpty()) tag = "working"
            if (on && !was) { removeCallbacks(ticker); post(ticker) }
        }
        if (!on) setWorking("")
        refreshSend()
    }

    // ── events from the PC ────────────────────────────────────────────────────────

    private fun handle(o: JSONObject) {
        uploads.toList().forEach { it.onEvent(o) }
        when (o.optString("ev")) {
            "command_output" -> addCommandOutput(o.optString("command"), o.optString("text"))
            "sessions_changed" -> if (screen == Screen.LIST) Link.send("list")
            "sessions" -> renderSessions(o.optJSONArray("sessions") ?: JSONArray())
            "recent" -> { recentRows = o.optJSONArray("sessions") ?: JSONArray(); if (screen == Screen.LIST) renderSessions(allRows) }
            "history" -> if (screen == Screen.CHAT && (sid.isEmpty() || sid == o.optString("session_id"))) loadHistory(o)
            "user" -> addUser(o.optString("text"), o.optBoolean("queued"))
            "busy" -> setBusy(o.optBoolean("on"))
            "thinking" -> { if (busy) setWorking(o.optString("tool").takeIf { it.isNotEmpty() }?.let { "preparing $it…" } ?: "thinking…") }
            "delta" -> appendDelta(o.optString("text"))
            "tool" -> addTool(o.optString("id"), o.optString("name"), o.optString("context"))
            "tool_done" -> toolDone(o.optString("id"), o.optBoolean("error"), o.optString("summary"))
            "complete" -> complete(o.optString("text"), o.optString("outcome"))
            "prompt" -> addPrompt(o)
            "prompt_done" -> promptCards.remove(o.optString("prompt_id"))?.let { (it.parent as? ViewGroup)?.removeView(it) }
            "notice" -> addNote(o.optString("text"))
            "error" -> { toast(o.optString("text")); if (o.optBoolean("fatal") && o.optString("text").startsWith("Not paired")) { Prefs.unpair(this); Link.stop(); showPair() } }
            "alert" -> if (o.optString("kind") == "open" && o.optString("session_id").isNotEmpty() && visible)
                openSession(o.optString("session_id"))
        }
    }

    private fun loadHistory(o: JSONObject) {
        val msgs = messages ?: return
        val sc = scroll
        val atEnd = sc == null || sc.scrollY + sc.height >= msgs.height - dp(80)
        val keepY = sc?.scrollY ?: 0
        if (o.optBoolean("resync") && (stream != null || promptCards.isNotEmpty())) return  // a new turn already started
        sid = o.optString("session_id"); Link.openSession = sid; Prefs.setLastSession(this, sid)
        sessionTitle = o.optString("title").ifEmpty { listTitles[sid]?.takeIf { it.isNotEmpty() } ?: sessionTitle.takeIf { it != "Opening…" && it.isNotEmpty() } ?: "Untitled session" }
        titleView.text = sessionTitle
        setSub(listOf(shortModel(o.optString("model")), o.optString("cwd").replace(Regex("^/home/[^/]+"), "~")).filter { it.isNotEmpty() }.joinToString("  ·  "))
        msgs.removeAllViews(); toolRows.clear(); promptCards.clear(); stream = null; streamText.clear()
        val items = o.optJSONArray("items") ?: JSONArray()
        if (items.length() == 0) addNote("Nothing here yet. Send a message to start.")
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            when (it.optString("k")) {
                "user" -> addUser(it.optString("text"), false, scrollDown = false)
                "assistant" -> addAssistant(it.optString("text"))
                "tool" -> addTool(it.optString("id"), it.optString("name"), it.optString("context"), scrollDown = false)
                "tool_done" -> toolDone(it.optString("id"), it.optBoolean("error"), it.optString("summary"))
            }
        }
        stream = null
        val prompts = o.optJSONArray("prompts") ?: JSONArray()
        for (i in 0 until prompts.length()) addPrompt(prompts.getJSONObject(i))
        setBusy(o.optBoolean("busy"))
        if (!o.optBoolean("resync") || atEnd) scrollToEnd() else sc?.post { sc.scrollTo(0, keepY) }
    }

    private fun addUser(text: String, queued: Boolean, scrollDown: Boolean = true) {
        val msgs = messages ?: return
        endStream()
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END; setPadding(dp(40), dp(10), 0, dp(4)) }
        val r = dpf(12f); val tight = dpf(4f)
        // "[Attached image: /path (...)]" lines become previews instead of raw paths
        val shown = text.lines().filterNot { it.startsWith("[Attached ") }.joinToString("\n").trim()
        val media = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        Media.attach(this, media, text)
        if (media.childCount > 0) wrap.addView(media, LinearLayout.LayoutParams(-1, -2))
        if (shown.isNotEmpty()) wrap.addView(label(shown, 15.5f, Ui.USER_TEXT).apply {
            background = Ui.bubbleBg(Ui.USER_BUB, r, r, tight, r)
            setPadding(dp(13), dp(9), dp(13), dp(9)); setTextIsSelectable(true)
            if (queued) alpha = 0.7f
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = if (media.childCount > 0) dp(6) else 0 })
        msgs.addView(wrap)
        if (scrollDown) scrollToEnd()
    }

    private fun assistantView(): TextView = label("", 15.5f, Ui.TEXT).apply {
        setPadding(0, dp(8), 0, dp(4)); setLineSpacing(0f, 1.25f); setTextIsSelectable(true)
    }

    private fun addAssistant(text: String) {
        val msgs = messages ?: return
        msgs.addView(assistantView().apply { this.text = Md.render(text, Ui.TOOL_BG, Ui.TEXT, Ui.ACCENT) })
        addMediaFor(text)
    }

    private fun addMediaFor(text: String) {
        val msgs = messages ?: return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        Media.attach(this, box, text)
        if (box.childCount > 0) msgs.addView(box)
    }

    private fun appendDelta(t: String) {
        val msgs = messages ?: return
        if (stream == null) { stream = assistantView(); streamText.clear(); msgs.addView(stream) }
        streamText.append(t)
        stream?.text = Md.render(streamText.toString().trimStart('\n'), Ui.TOOL_BG, Ui.TEXT, Ui.ACCENT)
        if (busy) setWorking("writing…")
        scrollToEnd()
    }

    private fun endStream() { stream = null; streamText.clear() }

    private fun complete(text: String, outcome: String) {
        val msgs = messages ?: return
        val view = stream ?: assistantView().also { if (text.isNotBlank()) msgs.addView(it) }
        if (text.isNotBlank()) { view.text = Md.render(text, Ui.TOOL_BG, Ui.TEXT, Ui.ACCENT); addMediaFor(text) }
        else if (streamText.isEmpty()) msgs.removeView(view)
        endStream()
        if (outcome == "interrupted" || outcome == "cancelled") { stopRequested = false; addNote("Stopped.") }
        else if (outcome == "failed") addNote("That turn failed. Check the terminal on your PC.")
        scrollToEnd()
    }

    private fun addTool(id: String, name: String, context: String, scrollDown: Boolean = true) {
        val msgs = messages ?: return
        endStream()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(8), dp(6))
            background = Ui.rect(Ui.TOOL_BG, dpf(8f), Ui.STROKE, dp(1))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(2) }
        }
        row.addView(label("› $name" + if (context.isNotEmpty()) "  $context" else "", 12.5f, Ui.TEXT_DIM).apply {
            typeface = Typeface.MONOSPACE; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (!Prefs.showTools(this)) row.visibility = View.GONE
        msgs.addView(row)
        if (id.isNotEmpty()) toolRows[id] = row
        if (busy) setWorking("running $name…")
        if (scrollDown) scrollToEnd()
    }

    private fun toolDone(id: String, error: Boolean, summary: String) {
        val row = toolRows[id] ?: return
        val clean = summary.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty() && !error) return
        row.addView(label(if (error) "failed  ${clean.take(160)}" else clean.take(160), 12f, if (error) Ui.BAD else Ui.MUTED).apply {
            typeface = Typeface.MONOSPACE; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), dp(3), 0, 0)
        })
    }

    private fun addCommandOutput(cmd: String, text: String) {
        val msgs = messages ?: return
        endStream()
        msgs.addView(label(cmd, 12.5f, Ui.TEXT_DIM).apply { typeface = Typeface.MONOSPACE; setPadding(0, dp(10), 0, 0) })
        msgs.addView(label("", 14f, Ui.TEXT).apply {
            this.text = Md.render(text, Ui.SURFACE_HI, Ui.TEXT, Ui.ACCENT); setTextIsSelectable(true); setLineSpacing(0f, 1.2f)
            background = Ui.rect(Ui.TOOL_BG, dpf(6f)); setPadding(dp(10), dp(8), dp(10), dp(8))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        scrollToEnd()
    }

    private fun addNote(text: String) {
        val msgs = messages ?: return
        if (text.isBlank()) return
        msgs.addView(label(text, 13f, Ui.MUTED).apply { setPadding(0, dp(8), 0, dp(4)) })
        scrollToEnd()
    }

    /** Approval or question card: what Hermes wants, and buttons that answer it. */
    private fun addPrompt(p: JSONObject) {
        val msgs = messages ?: return
        val id = p.optString("prompt_id")
        if (id.isEmpty() || promptCards.containsKey(id)) return
        endStream()
        val approval = p.optString("kind") == "approval"
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.rect(Ui.SURFACE, dpf(10f), Ui.STROKE_HI, dp(1))
        }
        card.addView(label(if (approval) "Approval needed" else "Hermes is asking", 13f, Ui.ACCENT, Ui.MEDIUM))
        p.optString("description").takeIf { it.isNotBlank() }?.let {
            card.addView(label(it, 14.5f, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0) })
        }
        p.optString("command").takeIf { it.isNotBlank() }?.let {
            card.addView(label(it, 12.5f, Ui.TEXT).apply {
                typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
                background = Ui.rect(Ui.TOOL_BG, dpf(6f)); setPadding(dp(10), dp(8), dp(10), dp(8))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        if (approval) {
            val choices = p.optJSONArray("choices")?.let { a -> (0 until a.length()).map { a.getString(it) } }
                ?.ifEmpty { null } ?: listOf("once", "session", "always", "deny")
            val names = mapOf("once" to "Allow once", "session" to "Allow for this session",
                "always" to "Always allow", "deny" to "Deny")
            for (c in choices) {
                val b = if (c == "once") accentButton(names[c] ?: c) { answer(id, c, true) }
                else ghostButton(names[c] ?: c, if (c == "deny") Ui.BAD else Ui.TEXT_DIM) { answer(id, c, true) }
                buttons.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
        } else {
            val opts = p.optJSONArray("choices")?.takeIf { it.length() > 0 } ?: p.optJSONArray("options")
            if (opts != null) for (i in 0 until opts.length()) {
                val v = opts.opt(i).let { if (it is JSONObject) it.optString("label", it.optString("value")) else it.toString() }
                buttons.addView(ghostButton(v, Ui.TEXT) { answer(id, v, false) },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
            val other = EditText(this).apply {
                hint = "Type an answer"; setHintTextColor(Ui.MUTED); setTextColor(Ui.TEXT); size(15f)
                background = Ui.rect(Ui.TOOL_BG, dpf(8f)); setPadding(dp(10), dp(10), dp(10), dp(10))
                imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setOnEditorActionListener { v, _, _ -> answer(id, v.text.toString(), false); true }
            }
            buttons.addView(other, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        card.addView(buttons)
        val holder = FrameLayout(this).apply { setPadding(0, dp(8), 0, dp(8)); addView(card) }
        msgs.addView(holder); promptCards[id] = holder
        scrollToEnd()
    }

    private fun answer(id: String, value: String, approval: Boolean) {
        if (value.isBlank()) return
        val ok = if (approval) Link.send("approve", "prompt_id" to id, "choice" to value)
        else Link.send("answer", "prompt_id" to id, "answer" to value)
        if (!ok) { toast("Not connected to your PC."); return }
        promptCards.remove(id)?.let { h ->
            (h.parent as? ViewGroup)?.removeView(h)
            addNote(if (approval) "You chose: " + value.replaceFirstChar { it.uppercase() } else "You answered: $value")
        }
        hideKeyboard()
    }

    // ── bits ──────────────────────────────────────────────────────────────────────

    private fun scrollToEnd() {
        val sc = scroll ?: return; val msgs = messages ?: return
        sc.post { sc.scrollTo(0, msgs.height) }   // not fullScroll(): that steals focus from the composer
    }

    private fun space(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun toast(s: String) { if (s.isNotBlank()) android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show() }

    @Suppress("unused") private val unusedColor = Color.TRANSPARENT
}
