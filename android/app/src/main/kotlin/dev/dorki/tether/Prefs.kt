package dev.dorki.tether

import android.content.Context
import android.net.Uri

/** Everything the app remembers. One paired PC; settings are plain prefs. */
object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("tether", Context.MODE_PRIVATE)

    data class Host(val name: String, val token: String, val fp: String, val lan: String, val ts: String, val port: Int)

    fun host(ctx: Context): Host? {
        val s = p(ctx)
        val token = s.getString("token", "") ?: ""
        if (token.isEmpty()) return null
        return Host(s.getString("name", "PC") ?: "PC", token, s.getString("fp", "") ?: "",
            s.getString("lan", "") ?: "", s.getString("ts", "") ?: "", s.getInt("port", 8787))
    }

    /** Parse a `hermesrc://pair?...` link from /rc. Returns the session id it points at ("" if none). */
    fun pair(ctx: Context, link: String): String? {
        val u = Uri.parse(link.trim())
        if (u.scheme != "hermesrc" || u.host != "pair") return null
        val tok = u.getQueryParameter("tok") ?: return null
        val fp = u.getQueryParameter("fp") ?: return null
        p(ctx).edit()
            .putString("token", tok).putString("fp", fp.lowercase())
            .putString("lan", u.getQueryParameter("lan") ?: "")
            .putString("ts", u.getQueryParameter("ts") ?: "")
            .putString("name", u.getQueryParameter("host") ?: "PC")
            .putInt("port", u.getQueryParameter("port")?.toIntOrNull() ?: 8787)
            .apply()
        return u.getQueryParameter("sid") ?: ""
    }

    fun unpair(ctx: Context) = p(ctx).edit().remove("token").remove("fp").apply()

    fun theme(ctx: Context) = p(ctx).getString("theme", "graphite") ?: "graphite"
    fun setTheme(ctx: Context, v: String) = p(ctx).edit().putString("theme", v).apply()
    fun textSize(ctx: Context) = p(ctx).getString("text", "normal") ?: "normal"
    fun setTextSize(ctx: Context, v: String) = p(ctx).edit().putString("text", v).apply()
    fun secureScreen(ctx: Context) = p(ctx).getBoolean("secure", false)
    fun setSecureScreen(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("secure", v).apply()

    fun notifyApprovals(ctx: Context) = p(ctx).getBoolean("n_approve", false)
    fun setNotifyApprovals(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("n_approve", v).apply()
    fun notifyDone(ctx: Context) = p(ctx).getBoolean("n_done", false)
    fun setNotifyDone(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("n_done", v).apply()
    fun stayConnected(ctx: Context) = p(ctx).getBoolean("stay", true)
    fun setStayConnected(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("stay", v).apply()
    fun showTools(ctx: Context) = p(ctx).getBoolean("tools", true)
    fun setShowTools(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("tools", v).apply()

    /** One-tap messages above the composer. */
    fun quick(ctx: Context): List<String> {
        val raw = p(ctx).getString("quick", null) ?: return listOf("Continue", "What's left?", "Back it up")
        return try { org.json.JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } } catch (e: Exception) { emptyList() }
    }
    fun setQuick(ctx: Context, v: List<String>) = p(ctx).edit().putString("quick", org.json.JSONArray(v).toString()).apply()

    fun lastSession(ctx: Context) = p(ctx).getString("last", "") ?: ""
    fun setLastSession(ctx: Context, v: String) = p(ctx).edit().putString("last", v).apply()
}
