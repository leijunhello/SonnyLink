package com.sonnyapp

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.sonnyapp.diag.CrashLog
import com.sonnyapp.sync.BackupService
import com.sonnyapp.theme.SonnyAppTheme
import com.sonnyapp.ui.AppRoot

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 取景时不要息屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // 刷新率：平常跑屏幕上限，取景时降到 60Hz（见 RefreshRate 的说明）。
        RefreshRate.attach(window)

        // 本地崩溃记录：只在应用私有目录留一份堆栈，供用户自己复制出来。
        // 不联网、不上传 —— 详见 CrashLog 的说明。
        try {
            CrashLog.install(applicationContext)
        } catch (e: Exception) {
            // 记录器本身出问题不能影响启动
        }

        // Android 16/17 的局域网访问权限。
        // 在 Android 17 上它对应 appop ACCESS_LOCAL_NETWORK；
        // 如果不是运行时权限，这次请求会静默失败，无副作用。
        val wanted = ArrayList<String>()
        try {
            if (checkSelfPermission(PERM_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
                wanted.add(PERM_LOCAL_NETWORK)
            }
        } catch (e: Exception) {
            // ignore
        }
        // Android 13+ 读 Wi-Fi SSID 需要它（声明了 neverForLocation，不涉及定位）
        // 同版本起前台服务通知也要 POST_NOTIFICATIONS；拒绝只是看不到通知，不影响保活
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission(PERM_NEARBY_WIFI) != PackageManager.PERMISSION_GRANTED) {
                    wanted.add(PERM_NEARBY_WIFI)
                }
            } catch (e: Exception) {
                // ignore
            }
            try {
                if (checkSelfPermission(PERM_POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    wanted.add(PERM_POST_NOTIFICATIONS)
                }
            } catch (e: Exception) {
                // ignore
            }
        }
        if (wanted.isNotEmpty()) {
            try {
                requestPermissions(wanted.toTypedArray(), REQ_LOCAL_NETWORK)
            } catch (e: Exception) {
                // 不是运行时权限就静默失败
            }
        }

        setContent {
            SonnyAppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppRoot()
                }
            }
        }

        // 归档队列：载入历史队列并尝试补传。
        // 连相机热点时没有 VALIDATED 网络，这里会自动跳过、只保留队列。
        try {
            BackupService.init(applicationContext)
            BackupService.maybeAutoUpload()
        } catch (e: Exception) {
            // 归档是附加功能，任何异常都不能影响主流程
        }
    }

    companion object {
        private const val PERM_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val PERM_NEARBY_WIFI = "android.permission.NEARBY_WIFI_DEVICES"
        private const val PERM_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        private const val REQ_LOCAL_NETWORK = 1001
    }
}
