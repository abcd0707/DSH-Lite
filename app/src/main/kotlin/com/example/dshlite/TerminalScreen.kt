package com.example.dshlite

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.terminal.Terminal as ConnectBotTerminal
import org.json.JSONObject
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.theme.MochiTheme
import java.util.concurrent.TimeUnit

/**
 * 本机 Ubuntu 终端。shell 由引擎桥通过 node-pty 启动；界面使用 ConnectBot
 * termlib 的原生 Compose 终端渲染（libvterm），不依赖 WebView。
 */
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime by RuntimeController.state.collectAsState()
    val ready = runtime.ready
    val colors = MochiTheme.colorScheme

    LaunchedEffect(Unit) { RuntimeController.attach(context) }
    LaunchedEffect(ready?.port, ready?.token) {
        if (ready == null) TerminalController.reset()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MochiBackButton(onClick = onBack)
            MochiText(
                "终端",
                style = MochiTheme.textStyles.navTitle,
                modifier = Modifier.padding(start = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            MochiText(
                if (ready != null) "Ubuntu · /root/work" else "本机引擎未运行",
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }

        if (ready != null) {
            NativeTerminal(ready, Modifier.weight(1f))
        } else {
            TerminalEmptyState(
                state = runtime,
                onStart = { RuntimeController.start(context) },
            )
        }
    }
}

private class TerminalConnection(private val ready: ReadyInfo) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var generation = 0
    private var closed = false
    var status by mutableStateOf("连接中…")
        private set

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        looper = Looper.getMainLooper(),
        initialRows = 24,
        initialCols = 80,
        defaultForeground = Color(0xFFE6EDF3),
        defaultBackground = Color(0xFF0B0F14),
        onKeyboardInput = { bytes -> sendInput(bytes) },
        onResize = { dimensions -> sendResize(dimensions.rows, dimensions.columns) },
    )

    private fun reportStatus(text: String) {
        mainHandler.post { if (!closed) status = text }
    }

    fun connect() {
        val gen = ++generation
        socket?.cancel()
        reportStatus("连接中…")
        val request = Request.Builder()
            .url("ws://127.0.0.1:${ready.port}/v1/terminal")
            .header("Authorization", "Bearer ${ready.token}")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation) return
                reportStatus("已连接")
                val dimensions = emulator.dimensions
                sendResize(dimensions.rows, dimensions.columns)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.optString("type")) {
                    "output" -> {
                        val bytes = message.optString("data").toByteArray(Charsets.UTF_8)
                        if (bytes.isNotEmpty()) {
                            mainHandler.post {
                                if (gen == generation) emulator.writeInput(bytes, 0, bytes.size)
                            }
                        }
                    }
                    "ready" -> reportStatus("已连接")
                    "exit" -> reportStatus("已退出")
                    "error" -> reportStatus(message.optString("message").ifBlank { "终端错误" })
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (gen == generation) reportStatus("已断开")
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen == generation) reportStatus("已断开")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen == generation) reportStatus("连接失败")
            }
        })
    }

    fun reconnect() = connect()

    fun sendInput(bytes: ByteArray) {
        val data = String(bytes, Charsets.UTF_8)
        send(JSONObject().put("type", "input").put("data", data))
    }

    private fun sendResize(rows: Int, columns: Int) {
        send(JSONObject().put("type", "resize").put("rows", rows).put("cols", columns))
    }

    private fun send(message: JSONObject) {
        val current = socket ?: return
        runCatching { current.send(message.toString()) }
    }

    fun close() {
        closed = true
        generation++
        socket?.close(1000, "screen closed")
        socket = null
    }
}

/**
 * 终端会话脱离页面生命周期：退出终端页后 WebSocket 和 pty 保持，重新进入
 * 继续同一个 shell。只有引擎端口/token 改变或显式重连时才换新会话。
 */
private object TerminalController {
    private var key: String? = null
    private var connection: TerminalConnection? = null

    fun connection(ready: ReadyInfo): TerminalConnection {
        val nextKey = "${ready.port}:${ready.token}"
        val existing = connection
        if (existing != null && key == nextKey) return existing
        existing?.close()
        val created = TerminalConnection(ready)
        connection = created
        key = nextKey
        created.connect()
        return created
    }

    fun reset() {
        connection?.close()
        connection = null
        key = null
    }
}

@Composable
private fun NativeTerminal(ready: ReadyInfo, modifier: Modifier = Modifier) {
    val connection = remember(ready.port, ready.token) { TerminalController.connection(ready) }
    val status = connection.status
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val context = LocalContext.current
    val inputMethodManager = remember {
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    }

    // Android 收起键盘后，隐藏的 IME 输入框可能仍保有焦点；再次 requestFocus
    // 不会重新弹出。这里在点击终端时显式要求系统显示输入法。
    val showKeyboard: () -> Unit = {
        runCatching { focusRequester.requestFocus() }
        runCatching { keyboardController?.show() }
        view.post {
            val focused = view.rootView.findFocus() ?: view
            runCatching {
                inputMethodManager.showSoftInput(focused, InputMethodManager.SHOW_FORCED)
            }
        }
    }

    Column(modifier.fillMaxWidth().background(Color(0xFF0B0F14))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF111821))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TerminalKey("Ctrl-C") {
                    connection.sendInput(byteArrayOf(0x03))
                    showKeyboard()
                }
                TerminalKey("Esc") {
                    connection.sendInput(byteArrayOf(0x1b))
                    showKeyboard()
                }
                TerminalKey("Tab") {
                    connection.sendInput(byteArrayOf(0x09))
                    showKeyboard()
                }
                TerminalKey("清屏") {
                    connection.sendInput(byteArrayOf(0x0c))
                    showKeyboard()
                }
                TerminalKey("重连") {
                    connection.reconnect()
                    showKeyboard()
                }
            }
            MochiText(
                status,
                style = MochiTheme.textStyles.footnote,
                color = MochiTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            ConnectBotTerminal(
                terminalEmulator = connection.emulator,
                modifier = Modifier.fillMaxSize(),
                typeface = Typeface.MONOSPACE,
                initialFontSize = 12.sp,
                minFontSize = 7.sp,
                maxFontSize = 24.sp,
                backgroundColor = Color(0xFF0B0F14),
                foregroundColor = Color(0xFFE6EDF3),
                keyboardEnabled = true,
                showSoftKeyboard = true,
                focusRequester = focusRequester,
                onTerminalTap = showKeyboard,
            )
        }
    }
}

@Composable
private fun TerminalKey(label: String, onClick: () -> Unit) {
    MochiChip(
        label = label,
        selected = false,
        onClick = onClick,
    )
}

@Composable
private fun TerminalEmptyState(
    state: RuntimeUiState,
    onStart: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val busy = state.phase == Phase.STARTING || state.phase == Phase.INSTALLING
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MochiText(
            "终端需要本机引擎",
            style = MochiTheme.textStyles.titleLarge,
            color = colors.onSurface,
        )
        Spacer(Modifier.padding(4.dp))
        MochiText(
            when {
                !state.installed -> "还没有安装运行环境。请先到「设置 → 本机引擎」完成安装。"
                busy -> "正在启动本机引擎…"
                state.phase == Phase.FAILED -> state.message.ifBlank { "本机引擎启动失败。" }
                else -> "启动本机引擎后，就能在 Ubuntu 24.04 里执行 bash 命令。"
            },
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
        if (state.installed && !busy) {
            Spacer(Modifier.padding(6.dp))
            MochiButton(onClick = onStart, style = MochiButtonStyle.Tonal) {
                MochiText("启动本机引擎")
            }
        }
    }
}
