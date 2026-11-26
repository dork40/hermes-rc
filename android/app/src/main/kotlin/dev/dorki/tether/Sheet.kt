package dev.dorki.tether

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.dorki.tether.Ui.dp
import dev.dorki.tether.Ui.dpf
import dev.dorki.tether.Ui.label
import dev.dorki.tether.Ui.size

/**
 * Bottom sheets in the app's own look (instead of stock Android dialogs): a dimmed backdrop,
 * a surface card rising from the bottom with a grab handle, hairline-separated rows.
 */
object Sheet {
    private fun base(a: Activity, title: String, sub: String = ""): Pair<Dialog, LinearLayout> {
        val d = Dialog(a, android.R.style.Theme_Material_NoActionBar)
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, a.dp(10), 0, a.dp(18))
            background = Ui.bubbleBg(Ui.SURFACE, a.dpf(16f), a.dpf(16f), 0f, 0f, Ui.STROKE, a.dp(1))
            isClickable = true
        }
        card.addView(View(a).apply { background = Ui.rect(Ui.STROKE_HI, a.dpf(2f)) },
            LinearLayout.LayoutParams(a.dp(36), a.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(12) })
        card.addView(a.label(title, 17f, Ui.TEXT, Ui.MEDIUM).apply { setPadding(a.dp(22), a.dp(2), a.dp(22), 0) })
        if (sub.isNotEmpty()) card.addView(a.label(sub, 13.5f, Ui.MUTED).apply {
            setPadding(a.dp(22), a.dp(4), a.dp(22), 0); setLineSpacing(0f, 1.15f)
        })
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(10), 0, 0) }
        card.addView(ScrollView(a).apply { addView(body) }, LinearLayout.LayoutParams(-1, -2))
        val back = LinearLayout(a).apply {
            gravity = Gravity.BOTTOM; setBackgroundColor(Color.parseColor("#99000000"))
            setOnClickListener { d.dismiss() }
            addView(card, LinearLayout.LayoutParams(-1, -2))
        }
        d.setContentView(back)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        back.fitsSystemWindows = true
        return d to body
    }

    private fun row(a: Activity, text: String, detail: String, selected: Boolean, color: Int = Ui.TEXT, onClick: () -> Unit) =
        LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(22), a.dp(13), a.dp(22), a.dp(13)); isClickable = true
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            col.addView(a.label(text, 15.5f, color, if (selected) Ui.MEDIUM else Ui.SANS))
            if (detail.isNotEmpty()) col.addView(a.label(detail, 12.5f, Ui.MUTED).apply { setPadding(0, a.dp(2), 0, 0) })
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            if (selected) addView(View(a).apply { background = Ui.circle(Ui.ACCENT) }, LinearLayout.LayoutParams(a.dp(8), a.dp(8)))
            setOnClickListener { onClick() }
        }

    private fun hairline(a: Activity) = View(a).apply {
        setBackgroundColor(Ui.STROKE); layoutParams = LinearLayout.LayoutParams(-1, 1).apply { leftMargin = a.dp(22) }
    }

    /** Pick one of [options] (value to label, optional detail). */
    fun choose(a: Activity, title: String, options: List<Triple<String, String, String>>, current: String?,
               onPick: (String) -> Unit) {
        val (d, body) = base(a, title)
        options.forEachIndexed { i, (value, label, detail) ->
            if (i > 0) body.addView(hairline(a))
            body.addView(row(a, label, detail, value == current) { d.dismiss(); onPick(value) })
        }
        d.show()
    }

    fun confirm(a: Activity, title: String, message: String, yes: String, danger: Boolean = false, onYes: () -> Unit) {
        val (d, body) = base(a, title, message)
        val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(a.dp(18), a.dp(14), a.dp(18), 0) }
        buttons.addView(button(a, "Cancel", false) { d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = a.dp(6) })
        buttons.addView(button(a, yes, true, danger) { d.dismiss(); onYes() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = a.dp(6) })
        body.addView(buttons)
        d.show()
    }

    fun input(a: Activity, title: String, hint: String, prefill: String, action: String, mono: Boolean = false,
              onDone: (String) -> Unit) {
        val (d, body) = base(a, title)
        val field = EditText(a).apply {
            this.hint = hint; setText(prefill); setHintTextColor(Ui.MUTED); setTextColor(Ui.TEXT); size(14.5f)
            if (mono) typeface = Typeface.MONOSPACE
            background = Ui.rect(Ui.TOOL_BG, a.dpf(10f), Ui.STROKE, a.dp(1)); setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { v, _, _ -> d.dismiss(); onDone(v.text.toString()); true }
        }
        body.addView(field, LinearLayout.LayoutParams(-1, -2).apply { setMargins(a.dp(18), a.dp(4), a.dp(18), 0) })
        val buttons = LinearLayout(a).apply { setPadding(a.dp(18), a.dp(14), a.dp(18), 0) }
        buttons.addView(button(a, "Cancel", false) { d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = a.dp(6) })
        buttons.addView(button(a, action, true) { d.dismiss(); onDone(field.text.toString()) }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = a.dp(6) })
        body.addView(buttons)
        d.show()
        field.requestFocus()
    }

    private fun button(a: Activity, text: String, primary: Boolean, danger: Boolean = false, fn: () -> Unit): TextView =
        a.label(text, 15f, if (primary && !danger) Ui.ACCENT_IN else if (danger) Ui.BAD else Ui.TEXT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER; setPadding(a.dp(14), a.dp(13), a.dp(14), a.dp(13))
            background = if (primary && !danger) Ui.rect(Ui.ACCENT, a.dpf(10f))
            else Ui.rect(Color.TRANSPARENT, a.dpf(10f), if (danger) Ui.BAD else Ui.STROKE_HI, a.dp(1))
            setOnClickListener { fn() }
        }
}
