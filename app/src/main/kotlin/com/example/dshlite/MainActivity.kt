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
import androidx.core.content.ContextCompat
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

class MainActivity : ComponentActivity() {
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* 结果由下次启动/引擎启动时再次检查 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        AppTheme.attach(this)
        // M0 的安装和首次启动可能要几分钟；先避免息屏打断。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestStorageAccessIfNeeded()
        setContent {
            MochiTheme(controller = AppTheme.controller()) {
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
