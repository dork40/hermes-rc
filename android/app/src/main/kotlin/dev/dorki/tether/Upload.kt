package dev.dorki.tether

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Sends a file from the phone to the PC in 384 KB pieces. Each piece waits for the bridge's
 * acknowledgement, so a 1 GB video never floods the socket. Files land in ~/Downloads/Tether.
 */
class Upload(val uri: Uri, val name: String, val mime: String, val size: Long) {
    val id: String = UUID.randomUUID().toString()
    @Volatile var sent = 0L
    @Volatile var done = false
    @Volatile var failed = ""
    @Volatile var path = ""
    @Volatile var cancelled = false
    private val ack = Semaphore(0)

    val kind get() = when {
        mime.startsWith("image/") -> "Image"; mime.startsWith("video/") -> "Video"
        mime.startsWith("audio/") -> "Audio"; else -> "File"
    }

    /** Feed bridge events here (upload_progress / uploaded / error). */
    fun onEvent(o: JSONObject) {
        if (o.optString("id") != id) return
        when (o.optString("ev")) {
            "upload_progress" -> ack.release()
            "uploaded" -> { path = o.optString("path"); done = true; ack.release() }
        }
    }

    /** Blocking: run on a background thread. */
    fun run(ctx: Context, progress: () -> Unit) {
        try {
            if (!Link.send("upload_begin", "id" to id, "name" to name, "mime" to mime, "size" to size))
                throw IllegalStateException("not connected")
            ctx.contentResolver.openInputStream(uri).use { input ->
                input ?: throw IllegalStateException("can't read the file")
                val buf = ByteArray(384 * 1024)
                while (!cancelled) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val data = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
                    if (!Link.send("upload_chunk", "id" to id, "data" to data)) throw IllegalStateException("connection lost")
                    if (!ack.tryAcquire(60, TimeUnit.SECONDS)) throw IllegalStateException("PC stopped answering")
                    sent += n; progress()
                }
            }
            if (cancelled) return
            Link.send("upload_end", "id" to id)
            if (!ack.tryAcquire(60, TimeUnit.SECONDS) || !done) throw IllegalStateException("PC didn't confirm the file")
        } catch (e: Exception) {
            failed = e.message ?: "upload failed"
        }
        progress()
    }

    companion object {
        fun from(ctx: Context, uri: Uri): Upload {
            var name = "file"; var size = -1L
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) }
                }
            }
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            return Upload(uri, name, mime, size)
        }

        fun human(n: Long): String = when {
            n < 0 -> "?"
            n < 1024 -> "$n B"
            n < 1024 * 1024 -> "%.0f KB".format(n / 1024.0)
            n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / 1048576.0)
            else -> "%.2f GB".format(n / 1073741824.0)
        }
    }
}
