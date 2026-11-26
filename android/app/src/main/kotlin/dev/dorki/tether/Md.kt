package dev.dorki.tether

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** Tiny Markdown renderer for chat bubbles: headings, bullets, **bold**, *italic*, `code`, ``` blocks. */
object Md {
    fun render(src: String, codeBg: Int, codeFg: Int, accent: Int): CharSequence {
        val out = SpannableStringBuilder()
        val lines = src.replace("\r", "").split("\n")
        var inCode = false
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.trimStart().startsWith("```")) { inCode = !inCode; i++; continue }
            if (out.isNotEmpty()) out.append("\n")
            if (inCode) {
                val s = out.length; out.append(line.ifEmpty { " " })
                out.setSpan(TypefaceSpan("monospace"), s, out.length, X)
                out.setSpan(BackgroundColorSpan(codeBg), s, out.length, X)
                out.setSpan(ForegroundColorSpan(codeFg), s, out.length, X)
                i++; continue
            }
            val h = Regex("^(#{1,4})\\s+(.*)").find(line)
            val b = Regex("^\\s*([-*•]|\\d+\\.)\\s+(.*)").find(line)
            when {
                h != null -> {
                    val s = out.length; inline(out, h.groupValues[2], codeBg, codeFg)
                    out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, X)
                    out.setSpan(RelativeSizeSpan(if (h.groupValues[1].length == 1) 1.12f else 1.04f), s, out.length, X)
                }
                b != null -> {
                    val s = out.length
                    val marker = b.groupValues[1].let { if (it.endsWith(".")) "$it " else "•  " }
                    out.append(marker)
                    out.setSpan(ForegroundColorSpan(accent), s, s + marker.length, X)
                    inline(out, b.groupValues[2], codeBg, codeFg)
                    out.setSpan(LeadingMarginSpan.Standard(12, 36), s, out.length, X)
                }
                else -> inline(out, line, codeBg, codeFg)
            }
            i++
        }
        return out
    }

    private const val X = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private val TOKEN = Regex("`([^`]+)`|\\*\\*([^*]+)\\*\\*|\\*([^*\\s][^*]*)\\*")

    private fun inline(out: SpannableStringBuilder, text: String, codeBg: Int, codeFg: Int) {
        var last = 0
        for (m in TOKEN.findAll(text)) {
            out.append(text, last, m.range.first)
            val s = out.length
            when {
                m.groupValues[1].isNotEmpty() -> {
                    out.append(m.groupValues[1])
                    out.setSpan(TypefaceSpan("monospace"), s, out.length, X)
                    out.setSpan(BackgroundColorSpan(codeBg), s, out.length, X)
                    out.setSpan(ForegroundColorSpan(codeFg), s, out.length, X)
                }
                m.groupValues[2].isNotEmpty() -> { out.append(m.groupValues[2]); out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, X) }
                else -> { out.append(m.groupValues[3]); out.setSpan(StyleSpan(Typeface.ITALIC), s, out.length, X) }
            }
            last = m.range.last + 1
        }
        out.append(text, last, text.length)
    }
}
