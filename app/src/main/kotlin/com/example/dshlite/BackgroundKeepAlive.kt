package com.example.dshlite

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 后台保活开关。开启后由前台服务持有引擎并显示常驻通知。 */
object BackgroundKeepAlive {
    private const val PREFS_NAME = "dshlite_settings"
    private const val KEY_ENABLED = "background_keepalive"

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled

    @Volatile
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        _enabled.value = p.getBoolean(KEY_ENABLED, true)
    }

    @Synchronized
    fun setEnabled(context: Context, value: Boolean) {
        init(context)
        prefs?.edit()?.putBoolean(KEY_ENABLED, value)?.apply()
        _enabled.value = value
        if (value) start(context) else stop(context)
    }

    fun startIfEnabled(context: Context) {
        init(context)
        if (_enabled.value) start(context)
    }

    fun start(context: Context) {
        init(context)
        if (!_enabled.value) return
        val app = context.applicationContext
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, KeepAliveService::class.java))
        }
    }

    fun stop(context: Context) {
        runCatching {
            context.applicationContext.stopService(
                Intent(context.applicationContext, KeepAliveService::class.java),
            )
        }
    }
}
