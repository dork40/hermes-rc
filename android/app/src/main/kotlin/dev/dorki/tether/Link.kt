package dev.dorki.tether

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * The one connection to the bridge on the PC. Tries home Wi-Fi first, then Tailscale.
 * TLS is pinned to the certificate fingerprint from the pairing code, so nothing else
 * on the network can pretend to be the PC.
 */
object Link {
    enum class State { OFFLINE, CONNECTING, ONLINE, UNPAIRED }

    var state = State.OFFLINE; private set
    var route = ""; private set           // "home Wi-Fi" / "Tailscale"
    var hostName = ""; private set
    var lastError = ""; private set
    var openSession = ""                  // session the phone is viewing (bridge remembers too)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = linkedSetOf<(JSONObject) -> Unit>()
    private val stateListeners = linkedSetOf<() -> Unit>()
    private var ws: WebSocket? = null
    private var http: OkHttpClient? = null
    private var base = ""
    private var app: Context? = null
    private var wanted = false
    private var attempt = 0
    private var generation = 0  // bumps on every (re)connect so stale callbacks are ignored

    fun listen(l: (JSONObject) -> Unit) { listeners += l }
    fun unlisten(l: (JSONObject) -> Unit) { listeners -= l }
    fun watch(l: () -> Unit) { stateListeners += l }
    fun unwatch(l: () -> Unit) { stateListeners -= l }

    fun start(ctx: Context) {
        app = ctx.applicationContext
        wanted = true
        if (state == State.ONLINE || state == State.CONNECTING) return
        connect(0)
    }

    fun stop() {
        wanted = false
        generation++
        ws?.close(1000, "bye"); ws = null
        setState(State.OFFLINE)
    }

    /** Network changed: if we're on Tailscale, try home Wi-Fi again (faster, no relay). */
    fun networkChanged() {
        if (!wanted) return
        if (state == State.ONLINE && route == "home Wi-Fi") return
        attempt = 0
        main.postDelayed({ generation++; ws?.cancel(); connect(0) }, 1500)
    }

    fun reconnectNow() { if (wanted && state != State.ONLINE) { attempt = 0; generation++; ws?.cancel(); connect(0) } }

    fun send(op: String, vararg kv: Pair<String, Any?>): Boolean {
        val o = JSONObject().put("op", op)
        for ((k, v) in kv) o.put(k, v)
        return ws?.send(o.toString()) == true && state == State.ONLINE
    }

    /** Download a file from the PC (blocking; call off the main thread). Null if unavailable. */
    fun fetch(path: String): ByteArray? {
        val c = http ?: return null
        val h = app?.let { Prefs.host(it) } ?: return null
        val url = "$base/file?path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${h.token}").build()
        return try {
            c.newBuilder().readTimeout(120, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.bytes() else null
            }
        } catch (e: Exception) { null }
    }

    private fun setState(s: State) {
        state = s
        main.post { stateListeners.toList().forEach { it() } }
    }

    private fun routes(h: Prefs.Host) = buildList {
        if (h.lan.isNotEmpty()) add("home Wi-Fi" to h.lan)
        if (h.ts.isNotEmpty()) add("Tailscale" to h.ts)
    }

    private fun connect(index: Int) {
        val ctx = app ?: return
        val h = Prefs.host(ctx)
        if (h == null) { setState(State.UNPAIRED); return }
        hostName = h.name
        val list = routes(h)
        if (index >= list.size) { retryLater(); return }
        val (name, addr) = list[index]
        setState(State.CONNECTING)
        val gen = ++generation
        val client = pinnedClient(h.fp, if (name == "home Wi-Fi") 2500L else 8000L)
        val req = Request.Builder().url("wss://$addr:${h.port}/").build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation) return
                webSocket.send(JSONObject().put("op", "hello").put("token", h.token)
                    .put("device", Build.MODEL).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val o = try { JSONObject(text) } catch (e: Exception) { return }
                when (o.optString("ev")) {
                    "ready" -> {
                        attempt = 0; route = name; lastError = ""
                        http = client; base = "https://$addr:${h.port}"
                        hostName = o.optString("host", h.name)
                        setState(State.ONLINE)
                    }
                    "error" -> if (o.optBoolean("fatal")) lastError = o.optString("text")
                }
                main.post { listeners.toList().forEach { it(o) } }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation) return
                lastError = t.message ?: t.javaClass.simpleName
                if (state == State.ONLINE) { setState(State.CONNECTING); connect(0) }  // dropped: start over
                else connect(index + 1)                                                // try next route
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != generation) return
                if (wanted) { setState(State.CONNECTING); retryLater() } else setState(State.OFFLINE)
            }
        })
    }

    private fun retryLater() {
        setState(State.OFFLINE)
        if (!wanted) return
        val gen = generation
        val delay = (listOf(1, 2, 4, 8, 15, 30).getOrElse(attempt) { 30 } * 1000L)
        attempt++
        main.postDelayed({ if (gen == generation && wanted && state != State.ONLINE) connect(0) }, delay)
    }

    /** OkHttp that only trusts the bridge's own certificate (SHA-256 of the DER bytes). */
    private fun pinnedClient(fp: String, connectMs: Long): OkHttpClient {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
                val got = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                    .joinToString("") { "%02x".format(it) }
                if (got != fp) throw CertificateException("certificate doesn't match the paired PC")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, tm)
            .hostnameVerifier { _, _ -> true }   // identity is the pinned cert, not a hostname
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
