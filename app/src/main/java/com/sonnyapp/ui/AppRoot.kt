package com.sonnyapp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

enum class AppMode { MENU, REMOTE, GALLERY, BACKUP }

/**
 * 顶层导航（只有四个页面，不需要导航库）。
 *
 * 从某个模式返回菜单时**必须断开相机连接** ——
 * 相机一次只能跑一种模式（遥控 或 DLNA），留着旧连接会干扰新模式。
 * 断开动作在各页面自己的 onBack 里做（它们才持有 ViewModel）。
 *
 * 首次启动先过协议页：没同意就不进入任何功能。
 * 这个门禁放在最外层而不是菜单里，是为了让"绕过入口"这条路根本不存在。
 */
@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("sonnyapp", 0) }
    var agreed by remember { mutableStateOf(prefs.getBoolean(KEY_AGREED, false)) }
    var browsingAgreement by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(AppMode.MENU) }

    if (!agreed) {
        AgreementScreen {
            prefs.edit().putBoolean(KEY_AGREED, true).apply()
            agreed = true
        }
        return
    }

    if (browsingAgreement) {
        AgreementScreen { browsingAgreement = false }
        return
    }

    when (mode) {
        AppMode.MENU -> MenuScreen(
            onRemote = { mode = AppMode.REMOTE },
            onGallery = { mode = AppMode.GALLERY },
            onBackup = { mode = AppMode.BACKUP },
            onAgreement = { browsingAgreement = true },
        )
        AppMode.REMOTE -> CameraScreen(onBack = { mode = AppMode.MENU })
        AppMode.GALLERY -> GalleryScreen(onBack = { mode = AppMode.MENU })
        AppMode.BACKUP -> BackupScreen(onBack = { mode = AppMode.MENU })
    }
}

private const val KEY_AGREED = "agreedTerms_v1"
