package com.example.dshlite

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.defaultTextStyles
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.mochiGlassMaterials
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

/** 在 Mochi 默认字阶上整体缩小约 1sp，适合小屏手机长时间阅读。 */
private fun compactTextStyles() = defaultTextStyles().let { base ->
    fun TextStyle.smaller(bySp: Int) = copy(
        fontSize = (fontSize.value - bySp).sp,
        lineHeight = (lineHeight.value - bySp * 2).sp,
    )
    base.copy(
        largeTitle = base.largeTitle.smaller(4),
        headlineSmall = base.headlineSmall.smaller(3),
        titleLarge = base.titleLarge.smaller(2),
        titleMedium = base.titleMedium.smaller(1),
        titleSmall = base.titleSmall.smaller(1),
        body = base.body.smaller(2),
        bodyLarge = base.bodyLarge.smaller(1),
        bodyMedium = base.bodyMedium.smaller(1),
        bodySmall = base.bodySmall.smaller(1),
        subhead = base.subhead.smaller(1),
        footnote = base.footnote.smaller(1),
        navTitle = base.navTitle.smaller(1),
    )
}

class MainActivity : ComponentActivity() {
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* 结果由下次启动/引擎启动时再次检查 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Android 11 及以下走 Mochi 的 GLSL 模糊捕获，旧 HWUI 在 setSurface(null)
        // 时可能空指针崩溃（GlLayerCapture.copy）；这些系统上只用原生/纯色回退。
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
            MochiGraphics.glslEnabled = false
        }
        AppTheme.attach(this)
        // M0 的安装和首次启动可能要几分钟；先避免息屏打断。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestStorageAccessIfNeeded()
        setContent {
            MochiTheme(
                controller = AppTheme.controller(),
                materials = mochiGlassMaterials(),
                textStyles = compactTextStyles(),
            ) {
                val dark = ui.feice.mochi.theme.MochiTheme.colorScheme.isDark
                LaunchedEffect(dark) {
                    val bg = if (dark) android.graphics.Color.parseColor("#141416")
                    else android.graphics.Color.parseColor("#F5F5F7")
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg))
                    WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !dark
                }
                ProvideMochiOverscroll {
                    DSHLiteApp()
                }
            }
        }
    }

    /**
     * 应用启动时申请共享存储访问权限，让引擎内 write/edit/apply_patch 与 bash
     * 对 /sdcard/Download 的写入尽量一致。Android 11+ 用「所有文件访问」设置页，
     * 低版本用运行时权限弹窗；用户拒绝不阻断 App 启动。
     */
    private fun requestStorageAccessIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!android.os.Environment.isExternalStorageManager()) {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            android.net.Uri.parse("package:$packageName"),
                        ),
                    )
                }
            }
        } else {
            val activity = this
            val needed = buildList {
                if (ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                if (ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (needed.isNotEmpty()) {
                runCatching { storagePermissionLauncher.launch(needed.toTypedArray()) }
            }
        }
    }
}
