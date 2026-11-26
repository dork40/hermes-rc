package dev.dorki.tether

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import org.json.JSONObject

/**
 * Keeps the link to the PC open while the app is in the background, so approvals and
 * "finished" alerts arrive as notifications. No Google push servers: the PC talks to the
 * phone directly.
 */
class LinkService : Service() {
    private val onEvent: (JSONObject) -> Unit = { handle(it) }
    private val onState: () -> Unit = { updateOngoing() }
    private var net: ConnectivityManager.NetworkCallback? = null
    private var wifi: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        startForeground(ONGOING_ID, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        Link.listen(onEvent)
        Link.watch(onState)
        Link.start(this)
        val cm = getSystemService(ConnectivityManager::class.java)
        net = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { Link.networkChanged() }
            override fun onLost(network: Network) { Link.networkChanged() }
        }.also { cm.registerDefaultNetworkCallback(it) }
        // Tailscale stays the default network when Wi-Fi comes back, so watch Wi-Fi itself too.
        wifi = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { Link.networkChanged() }
        }.also {
            cm.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build(), it)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Link.start(this)
        return START_STICKY
    }

    override fun onDestroy() {
        Link.unlisten(onEvent); Link.unwatch(onState)
        net?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        wifi?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        super.onDestroy()
    }

    private fun updateOngoing() =
        getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing())

    private fun ongoing(): Notification {
        val text = when (Link.state) {
            Link.State.ONLINE -> "Connected to ${Link.hostName} over ${Link.route}"
            Link.State.CONNECTING -> "Connecting to ${Link.hostName}…"
            Link.State.UNPAIRED -> "Not paired. Run /rc on your PC."
            Link.State.OFFLINE -> "Can't reach ${Link.hostName}. Retrying."
        }
        return Notification.Builder(this, CH_LINK)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle("Tether").setContentText(text)
            .setOngoing(true).setContentIntent(openApp(this, ""))
            .build()
    }

    private fun handle(o: JSONObject) {
        if (o.optString("ev") != "alert") return
        val kind = o.optString("kind")
        val sid = o.optString("session_id")
        val viewing = MainActivity.visible && Link.openSession == sid
        when (kind) {
            "approval", "question" -> if (Prefs.notifyApprovals(this) && !viewing)
                post(sid, CH_NEEDS, o.optString("title"), o.optString("text"), Notification.CATEGORY_CALL,
                    if (kind == "approval") o.optString("prompt_id") else null)
            "done" -> if (Prefs.notifyDone(this) && !viewing && sid.isNotEmpty())
                post(sid, CH_DONE, o.optString("title"), o.optString("text"), Notification.CATEGORY_STATUS)
            "open" -> {
                if (MainActivity.visible) return  // the activity opens it itself
                post(sid, CH_NEEDS, o.optString("title", "Session ready"), "Tap to continue it here.",
                    Notification.CATEGORY_STATUS)
            }
        }
    }

    private fun post(sid: String, ch: String, title: String, text: String, cat: String, promptId: String? = null) {
        val b = Notification.Builder(this, ch)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(title)
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(cat).setAutoCancel(true).setContentIntent(openApp(this, sid))
        if (promptId != null) for ((choice, label) in listOf("once" to "Allow once", "deny" to "Deny")) {
            val i = Intent(this, ApproveReceiver::class.java).putExtra("sid", sid).putExtra("pid", promptId)
                .putExtra("choice", choice)
            val pi = PendingIntent.getBroadcast(this, (sid + choice).hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, label, pi).build())
        }
        val n = b.build()
        getSystemService(NotificationManager::class.java).notify(sid.hashCode(), n)
    }

    companion object {
        const val ONGOING_ID = 1
        const val CH_LINK = "link"
        const val CH_NEEDS = "needs"
        const val CH_DONE = "done"

        fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_LINK, "Connection", NotificationManager.IMPORTANCE_MIN)
                .apply { description = "Quiet status while Tether stays connected to your PC" })
            nm.createNotificationChannel(NotificationChannel(CH_NEEDS, "Needs you", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Hermes is waiting for an approval or an answer" })
            nm.createNotificationChannel(NotificationChannel(CH_DONE, "Finished", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Hermes finished replying" })
        }

        fun openApp(ctx: Context, sid: String): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java).putExtra("session", sid)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(ctx, sid.hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        fun ensure(ctx: Context) {
            if (Prefs.host(ctx) == null) return
            if (Prefs.stayConnected(ctx)) ctx.startForegroundService(Intent(ctx, LinkService::class.java))
            else Link.start(ctx)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.stayConnected(ctx)) LinkService.ensure(ctx)
    }
}

/** Allow / Deny straight from the notification. */
class ApproveReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val sid = intent.getStringExtra("sid") ?: return
        val ok = Link.send("approve_remote", "session_id" to sid, "prompt_id" to intent.getStringExtra("pid"),
            "choice" to (intent.getStringExtra("choice") ?: "deny"))
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.cancel(sid.hashCode())
        if (!ok) android.widget.Toast.makeText(ctx, "Not connected to your PC", android.widget.Toast.LENGTH_SHORT).show()
    }
}
