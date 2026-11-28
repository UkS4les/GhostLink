package dev.ghostlink.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.ghostlink.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Serviço em primeiro plano que roda o [NetWatch] a cada N minutos, mesmo com o app fechado.
 * Segura um wake lock parcial (CPU) enquanto está ligado, para o intervalo não "esticar" com a tela apagada.
 */
class NetWatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NetWatch.init(this)
        createChannels(this)
        wake = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ghostlink:netwatch")
            ?.apply { setReferenceCounted(false); acquire() }
        NetWatch.running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, ONGOING_ID, ongoing("iniciando…"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (intent?.action == ACTION_SCAN_NOW || loop?.isActive != true) restartLoop()
        return START_STICKY
    }

    private fun restartLoop() {
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                val events = runCatching { NetWatch.scanOnce(this@NetWatchService) }.getOrDefault(emptyList())
                events.forEach(::alert)
                val s = NetWatch.state.value
                val online = s.devices.count { it.online }
                val unknown = s.devices.count { it.online && !it.trusted }
                val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                val text = s.note?.takeIf { it.startsWith("fora") || it.startsWith("sem") || it.startsWith("VPN") }
                    ?: ("$online online" + (if (unknown > 0) " · $unknown desconhecido(s)" else "") + " · $time")
                getSystemService(NotificationManager::class.java)?.notify(ONGOING_ID, ongoing(text))
                delay(s.intervalMin.coerceAtLeast(1) * 60_000L)
            }
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ongoing(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NetWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CH_ONGOING)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Vigia da rede ativo")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Parar", stop)
            .build()
    }

    private fun alert(e: WatchEvent) {
        val title = when (e.kind) {
            WatchEvent.NEW -> "Novo aparelho na rede"
            WatchEvent.DOWN -> "Aparelho fora do ar"
            WatchEvent.UP -> "Aparelho de volta"
            else -> "Vigia da rede"
        }
        val n = NotificationCompat.Builder(this, CH_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(e.text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify((e.time % 100_000).toInt() + e.text.hashCode() % 1000, n)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        NetWatch.running.value = false
        super.onDestroy()
    }

    companion object {
        private const val CH_ONGOING = "netwatch"
        private const val CH_ALERTS = "netwatch_alerts"
        private const val ONGOING_ID = 4201
        private const val ACTION_STOP = "dev.ghostlink.netwatch.STOP"
        private const val ACTION_SCAN_NOW = "dev.ghostlink.netwatch.SCAN"

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, NetWatchService::class.java))

        /** Com o serviço ligado, varre agora e reinicia a contagem do intervalo. */
        fun scanNow(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, NetWatchService::class.java).setAction(ACTION_SCAN_NOW))

        fun stop(context: Context) {
            context.stopService(Intent(context, NetWatchService::class.java))
        }

        private fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CH_ONGOING, "Vigia (status)", NotificationManager.IMPORTANCE_LOW),
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_ALERTS, "Vigia (alertas)", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Aparelho desconhecido entrou ou aparelho importante caiu"
                },
            )
        }
    }
}
