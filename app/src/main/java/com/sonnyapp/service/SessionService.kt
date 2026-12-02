package com.sonnyapp.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sonnyapp.MainActivity
import com.sonnyapp.R

/**
 * 遥控会话保活。
 *
 * ## 它到底保什么
 *
 * 相机热点是**一个没有外网的 AP**。用户切到别的 App 看一眼微信，
 * 回来时常常发现取景断了、Wi-Fi 被系统收起、甚至要重新连相机。
 * 原因是进程被回收 + Wi-Fi 进入了省电状态。
 *
 * 这个服务做两件事：
 *  1. 前台服务 —— 抬高进程优先级，短暂切后台不被杀
 *  2. WIFI_MODE_FULL_HIGH_PERF 锁 —— 阻止 Wi-Fi 进入省电，保住到相机的链路
 *
 * ## 它做不到什么
 *
 * **屏幕上锁后取景一定会停**。GL 表面被系统收回，没有渲染目标，
 * 这不是靠 wake lock 能绕过的 —— 而且绕过才是错的（耗电、发热、骗用户）。
 * 这里的承诺只是"切出去再回来，不用重连"。
 *
 * ## 为什么用 connectedDevice 类型
 *
 * Android 14 起前台服务必须声明 type。这里的实际行为就是维持与
 * 局域网设备（相机）的连接，用 connectedDevice 名副其实；
 * 用 dataSync 会被系统按数据同步限流，用 mediaPlayback 则是撒谎。
 */
class SessionService : Service() {

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireWifiLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // startForeground 在 Android 12+ 可能抛 ForegroundServiceStartNotAllowedException，
        // Android 14+ 类型声明不对会抛 SecurityException。这些都必须在这里吞掉：
        // 保活只是「体验优化」，绝不能因为它让整个 App 在连接相机的那一刻崩掉。
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "无法进入前台，保活放弃: " + e.message)
            stopSelf()
            return START_NOT_STICKY
        }
        // 故意用 NOT_STICKY：取景流跑在本进程里，进程没了取景也就没了。
        // 用 STICKY 的话系统会把服务拉起来，但它此时什么也保不住 ——
        // 只会留下一条「遥控监看中」的假通知和一个常驻 Wi-Fi 锁，
        // 用户以为还在连着，实际早就断了。宁可老实消失。
        return START_NOT_STICKY
    }

    /**
     * 用户从最近任务里划掉 App。
     *
     * 划掉就等于「我不看了」—— 立刻停止，收起通知、放开 Wi-Fi 锁。
     * 不这么做的话通知会一直挂着，用户点「停止」之前 Wi-Fi 都进不了省电。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseWifiLock()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 通知

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "遥控会话",
            NotificationManager.IMPORTANCE_LOW,   // LOW：不出声、不弹横幅
        ).apply {
            description = "保持与相机的 Wi-Fi 连接，避免切到其它应用后断流"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("遥控监看中")
            .setContentText("正在保持与相机的 Wi-Fi 连接")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    // -------------------------------------------------------------- Wi-Fi 锁

    private fun acquireWifiLock() {
        if (wifiLock != null) return
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return
            val lock = wm.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "sonny:session",
            )
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi 锁获取失败: " + e.message)
        }
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi 锁释放失败: " + e.message)
        }
        wifiLock = null
    }

    companion object {
        private const val TAG = "SessionService"
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.sonnyapp.action.STOP_SESSION"

        /**
         * 启动保活。
         *
         * 用 ContextCompat.startForegroundService：API 26+ 必须走这个入口，
         * 直接 startService 会抛 IllegalStateException，而那个异常在
         * 连接流程里很容易被当成"连不上相机"。
         */
        fun start(context: Context) {
            try {
                val i = Intent(context, SessionService::class.java)
                ContextCompat.startForegroundService(context, i)
            } catch (e: Exception) {
                Log.w(TAG, "启动保活服务失败: " + e.message)
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, SessionService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "停止保活服务失败: " + e.message)
            }
        }
    }
}
