package com.example.dshlite

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 前台保活服务。
 *
 * 它不直接执行对话，而是让 App 进程保持“前台服务”优先级，同时持有网络/CPU
 * 所需的唤醒锁；引擎仍是 RuntimeController 管理的本机 DSH 进程。通知内容实时
 * 反映引擎和对话状态，用户点开即可回到 App。
 */
class KeepAliveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationJob: Job? = null
    private var notificationManager: NotificationManager? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        createChannel()
        startForegroundCompat(buildNotification("正在连接本机引擎…"))

        // 如果服务是被系统重新拉起而 App 页面不在，这里负责把运行时恢复。
        RuntimeController.attach(applicationContext)
        RuntimeController.ensureStarted(applicationContext)
        acquireWakeLock()

        notificationJob = scope.launch {
            combine(RuntimeController.state, ChatController.state) { runtime, chat ->
                backgroundStatus(runtime, chat)
            }
                .distinctUntilChanged()
                .collect { text -> updateNotification(text) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BackgroundKeepAlive.enabled.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(buildNotification("正在连接本机引擎…"))
        return START_STICKY
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        notificationJob = null
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DSHLite:keepalive")
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "DSH Lite 后台运行",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持本机引擎和对话连接在后台运行"
            setShowBadge(false)
        }
        notificationManager?.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_dsh)
        .setContentTitle("DSH Lite · 后台保活")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setOngoing(true)
        .setShowWhen(false)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                1001,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        notificationManager?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun backgroundStatus(runtime: RuntimeUiState, chat: ChatUiState): String {
        return when (runtime.phase) {
            Phase.INSTALLING -> runtime.progress?.label ?: "正在准备运行环境…"
            Phase.STARTING -> "正在启动本机引擎…"
            Phase.STOPPING -> "正在停止引擎…"
            Phase.FAILED -> runtime.message.take(100)
            Phase.NOT_INSTALLED -> "运行环境未安装"
            Phase.READY -> "运行环境已就绪，等待启动引擎"
            Phase.RUNNING -> when {
                chat.retryStatus != null -> chat.retryStatus.orEmpty().take(100)
                chat.connected && chat.running -> "引擎运行中 · 正在处理请求"
                chat.connected -> "引擎运行中 · 对话已连接"
                chat.modelReady == false -> "引擎运行中 · 等待配置模型"
                chat.error != null -> "引擎运行中 · 正在恢复连接"
                else -> "引擎运行中 · 正在连接对话"
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "dsh_lite_keepalive"
        private const val NOTIFICATION_ID = 4107
    }
}
