package com.example.dshlite

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLargeTitleScaffold
import ui.feice.mochi.theme.MochiTheme

@Composable
fun BackgroundSettingsScreen(onBack: () -> Unit) {
    val activity = LocalContext.current
    val appContext = activity.applicationContext
    val enabled by BackgroundKeepAlive.enabled.collectAsState()
    var notificationGranted by remember { mutableStateOf(hasNotificationPermission(appContext)) }
    var batteryIgnored by remember { mutableStateOf(isIgnoringBatteryOptimizations(appContext)) }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        notificationGranted = hasNotificationPermission(appContext)
    }

    fun refreshPermissions() {
        notificationGranted = hasNotificationPermission(appContext)
        batteryIgnored = isIgnoringBatteryOptimizations(appContext)
    }

    LifecycleResumeEffect(Unit) {
        refreshPermissions()
        onPauseOrDispose { }
    }

    MochiLargeTitleScaffold(
        title = "后台保活",
        subtitle = "让引擎和对话在后台继续运行",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        MochiListSection(header = "后台运行") {
            MochiListRow(
                title = "后台保活",
                subtitle = "使用前台服务和常驻通知，降低切到后台后引擎被系统回收的概率",
                trailing = {
                    MochiSwitch(
                        checked = enabled,
                        onCheckedChange = { value ->
                            BackgroundKeepAlive.setEnabled(appContext, value)
                        },
                    )
                },
            )
            MochiListRow(
                title = "当前状态",
                value = if (enabled) "已开启" else "已关闭",
            )
        }

        MochiListSection(header = "需要的权限") {
            MochiListRow(
                title = "通知权限",
                subtitle = when {
                    notificationGranted -> "已允许；后台运行时会在通知栏显示状态"
                    Build.VERSION.SDK_INT >= 33 -> "Android 13 及以上需要允许通知，才能显示后台运行提示"
                    else -> "当前系统无需单独申请通知权限"
                },
                trailing = {
                    if (notificationGranted) {
                        MochiText("已允许", style = MochiTheme.textStyles.footnote)
                    } else {
                        MochiButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 33) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openNotificationSettings(activity)
                                }
                            },
                            style = MochiButtonStyle.Text,
                        ) {
                            MochiText("允许")
                        }
                    }
                },
            )
            if (!notificationGranted) {
                MochiListRow(
                    title = "通知设置",
                    subtitle = "如果系统不再弹出授权窗口，可以在这里手动打开",
                    chevron = true,
                    onClick = { openNotificationSettings(activity) },
                )
            }
            MochiListRow(
                title = "忽略电池优化",
                subtitle = if (batteryIgnored) {
                    "已豁免；系统降低后台限制的概率更小"
                } else {
                    "允许系统不因为省电策略暂停本机引擎"
                },
                trailing = {
                    if (batteryIgnored) {
                        MochiText("已豁免", style = MochiTheme.textStyles.footnote)
                    } else {
                        MochiButton(
                            onClick = { requestIgnoreBatteryOptimization(activity) },
                            style = MochiButtonStyle.Text,
                        ) {
                            MochiText("允许")
                        }
                    }
                },
            )
            MochiListRow(
                title = "系统后台设置",
                subtitle = "部分手机还需要在系统设置里允许自启动或后台运行",
                chevron = true,
                onClick = { openAppDetails(activity) },
            )
        }

        MochiListSection(header = "说明") {
            MochiListRow(
                title = "前台服务",
                subtitle = "开启后 DSH Lite 会显示一个常驻通知，并尽量保持本机引擎和 WebSocket 连接；关闭后引擎仍可在前台正常使用。",
            )
            MochiListRow(
                title = "省电策略",
                subtitle = "不同品牌手机的后台策略不同；如果仍被系统停止，请把应用加入电池优化白名单，并在系统设置中允许自启动。",
            )
        }
    }
}

private fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestIgnoreBatteryOptimization(context: Context) {
    val intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    runCatching { context.startActivity(intent) }
        .onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { openAppDetails(context) }
}

private fun openAppDetails(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ),
        )
    }
}
