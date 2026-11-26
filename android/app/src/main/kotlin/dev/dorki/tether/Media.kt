package dev.dorki.tether

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.util.LruCache
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import dev.dorki.tether.Ui.dp
import dev.dorki.tether.Ui.dpf
import dev.dorki.tether.Ui.label
import java.io.File
import java.security.MessageDigest

/**
 * Pictures, video, audio and documents that show up in a chat: files you sent from the phone
 * and files Hermes made or mentions on the PC. Images preview inline; everything else opens in
 * the phone's own player/viewer after a one-time download.
 */
object Media {
    private val PATH = Regex("""(?<![\w/])((?:~|/home/[^/\s]+|/tmp)/[^\s`'"<>|\)\]]+?\.(png|jpe?g|gif|webp|bmp|heic|mp4|mov|webm|mkv|m4v|mp3|m4a|wav|ogg|opus|flac|aac|pdf))(?=$|[\s`'"<>|\)\],.:;!?])""",
        RegexOption.IGNORE_CASE)
    private val IMG = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic")
    private val VID = setOf("mp4", "mov", "webm", "mkv", "m4v")
    private val AUD = setOf("mp3", "m4a", "wav", "ogg", "opus", "flac", "aac")
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private val ATTACHED = Regex("""\[Attached \w+: (/.+?) \([^()]*\)\]""")

    fun paths(text: String): List<String> =
        (ATTACHED.findAll(text).map { it.groupValues[1] } + PATH.findAll(text).map { it.groupValues[1] })
            .distinct().take(8).toList()

    private fun ext(p: String) = p.substringAfterLast('.', "").lowercase()

    /** Adds previews for every media path found in [text] to [into]. */
    fun attach(a: Activity, into: LinearLayout, text: String) {
        for (p in paths(text)) into.addView(view(a, p))
    }

    private fun view(a: Activity, path: String): android.view.View {
        val e = ext(path)
        val name = path.substringAfterLast('/')
        if (e in IMG) {
            val iv = ImageView(a).apply {
                adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                background = Ui.rect(Ui.SURFACE, a.dpf(8f)); clipToOutline = true
                minimumHeight = a.dp(60); contentDescription = name
                setOnClickListener { full(a, path) }
            }
            val lp = LinearLayout.LayoutParams(a.dp(240), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = a.dp(6) }
            iv.layoutParams = lp
            iv.maxHeight = a.dp(320); iv.maxWidth = a.dp(300)
            thumbs.get(path)?.let { iv.setImageBitmap(it) } ?: Thread {
                val bytes = file(a, path)?.readBytes()
                val bmp = bytes?.let { decode(it, a.dp(600)) }
                a.runOnUiThread {
                    if (bmp != null) { thumbs.put(path, bmp); iv.setImageBitmap(bmp) }
                    else (iv.parent as? ViewGroup)?.let { p -> val i = p.indexOfChild(iv); p.removeView(iv)
                        p.addView(row(a, path, "Image", "not available on the PC"), i) }
                }
            }.start()
            return iv
        }
        val kind = when (e) { in VID -> "Video"; in AUD -> "Audio"; else -> "Document" }
        return row(a, path, kind, "tap to open")
    }

    private fun row(a: Activity, path: String, kind: String, hint: String) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9))
        background = Ui.rect(Ui.SURFACE, a.dpf(8f), Ui.STROKE, a.dp(1))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) }
        addView(a.label("$kind  ${path.substringAfterLast('/')}", 14f, Ui.TEXT))
        val sub = a.label(hint, 12f, Ui.MUTED).apply { typeface = Typeface.MONOSPACE }
        addView(sub)
        setOnClickListener { sub.text = "downloading…"; open(a, path) { sub.text = it } }
    }

    private fun decode(bytes: ByteArray, max: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1
        while (o.outWidth / s > max * 2 || o.outHeight / s > max * 2) s *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /** Cached copy of a PC file on the phone (downloads once). Blocking. */
    fun file(a: Activity, path: String): File? {
        val key = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        val dir = File(a.cacheDir, "media").apply { mkdirs() }
        val f = File(dir, key + "." + ext(path))
        if (f.length() > 0) return f
        val bytes = Link.fetch(path) ?: return null
        f.writeBytes(bytes)
        return f
    }

    private fun open(a: Activity, path: String, status: (String) -> Unit) {
        Thread {
            val f = file(a, path)
            a.runOnUiThread {
                if (f == null) { status("not available on the PC"); return@runOnUiThread }
                status("tap to open")
                val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(path)) ?: "*/*"
                try {
                    a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: Exception) { Toast.makeText(a, "No app on this phone opens that file.", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    /** Full-screen image; tap to close, Share to send it elsewhere. */
    private fun full(a: Activity, path: String) {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = FrameLayout(a)
        val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setOnClickListener { d.dismiss() } }
        box.addView(iv, FrameLayout.LayoutParams(-1, -1))
        val share = a.label("Share", 15f, Ui.TEXT, Ui.MEDIUM).apply {
            setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(14))
            setOnClickListener {
                Thread { file(a, path)?.let { f -> a.runOnUiThread {
                    val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
                    a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                } } }.start()
            }
        }
        box.addView(share, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.END)
            .apply { setMargins(0, 0, a.dp(12), a.dp(36)) })
        d.setContentView(box); d.show()
        Thread { val bmp = file(a, path)?.readBytes()?.let { decode(it, 2048) }; a.runOnUiThread { iv.setImageBitmap(bmp) } }.start()
    }
}
