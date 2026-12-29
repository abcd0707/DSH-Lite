package com.example.dshlite

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import org.json.JSONObject
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiCompactTitleScaffold
import ui.feice.mochi.navigation.MochiLargeTitleScaffold
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

private val PROVIDER_PROTOCOLS = listOf(
    "openai-completions" to "OpenAI",
    "openai-responses" to "Responses",
    "anthropic-messages" to "Anthropic",
    "google-generative-ai" to "Gemini",
)

private fun protocolLabel(api: String?): String =
    PROVIDER_PROTOCOLS.firstOrNull { it.first == api }?.second ?: (api ?: "—")

@Composable
private fun HealthDot(health: String) {
    val color = when (health) {
        "ready" -> MochiTheme.colorScheme.primary
        "missingKey" -> MochiTheme.colorScheme.error
        "inactive" -> MochiTheme.colorScheme.outline
        "misconfigured" -> MochiTheme.colorScheme.error
        else -> MochiTheme.colorScheme.outline
    }
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun ModelChannelsScreen(
    ready: ReadyInfo?,
    onBack: () -> Unit,
    onAddProvider: () -> Unit,
    onOpenProvider: (ProviderItem) -> Unit,
    onOpenDeepSeekKey: () -> Unit,
    onOpenEngine: () -> Unit,
) {
    val providers by ProviderController.state.collectAsState()
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<ModelCatalog?>(null) }
    var showDefaultPicker by remember { mutableStateOf(false) }
    var defaultSaving by remember { mutableStateOf(false) }
    var defaultError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ready?.port, ready?.token) {
        if (ready != null) ProviderController.refresh(ready)
    }
    LaunchedEffect(providers.snapshot, ready?.port, ready?.token) {
        if (ready != null && providers.snapshot != null) {
            catalog = runCatching { ProviderController.loadCatalog(ready) }.getOrNull()
        }
    }

    MochiLargeTitleScaffold(
        title = "模型渠道",
        subtitle = "DeepSeek 官方 API 与自定义模型提供商",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        if (ready == null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MochiText("引擎还没有运行。模型渠道保存在 DSH 里，需要引擎启动后才能读写。")
                MochiButton(onClick = onOpenEngine, style = MochiButtonStyle.Tonal) {
                    MochiText("打开运行环境")
                }
            }
            return@MochiLargeTitleScaffold
        }

        MochiListSection(header = "新对话默认模型") {
            val defaultSelection = catalog?.default ?: catalog?.effectiveSelection()
            MochiListRow(
                title = defaultSelection?.let { catalog?.label(it) } ?: "尚未配置模型",
                subtitle = when {
                    defaultSaving -> "正在保存…"
                    defaultError != null -> defaultError
                    catalog == null -> "正在读取模型目录…"
                    else -> "之后的新对话使用这个模型"
                },
                chevron = true,
                enabled = catalog?.groups?.isNotEmpty() == true && !defaultSaving,
                onClick = { showDefaultPicker = true },
            )
        }

        providers.error?.let { error ->
            MochiText(
                error,
                modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding),
                color = MochiTheme.colorScheme.error,
                style = MochiTheme.textStyles.footnote,
            )
        }

        MochiListSection(header = "官方渠道") {
            val official = providers.snapshot?.official.orEmpty()
            if (official.isEmpty()) {
                MochiListRow(
                    title = "DeepSeek 官方",
                    subtitle = "API Key",
                    chevron = true,
                    onClick = onOpenDeepSeekKey,
                )
            } else {
                official.forEach { channel ->
                    MochiListRow(
                        title = channel.name,
                        subtitle = "API Key · ${if (channel.configured) "已配置" else "未设置"}",
                        chevron = true,
                        status = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HealthDot(if (channel.configured) "ready" else "missingKey")
                                MochiText(
                                    if (channel.configured) "可用" else "缺少 Key",
                                    style = MochiTheme.textStyles.footnote,
                                    color = MochiTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = onOpenDeepSeekKey,
                    )
                }
            }
        }

        MochiListSection(header = "自定义渠道") {
            val custom = providers.snapshot?.providers.orEmpty()
            if (custom.isEmpty()) {
                MochiListRow(
                    title = "添加渠道",
                    subtitle = "OpenAI / Responses / Anthropic / Gemini 兼容接口",
                    chevron = true,
                    onClick = onAddProvider,
                )
            } else {
                custom.forEach { provider ->
                    MochiListRow(
                        title = provider.name,
                        subtitle = "${provider.protocolLabel} · ${provider.models.size} 个模型",
                        chevron = true,
                        status = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HealthDot(provider.health)
                                MochiText(
                                    providerHost(provider),
                                    style = MochiTheme.textStyles.footnote,
                                    color = MochiTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        },
                        onClick = { onOpenProvider(provider) },
                    )
                }
                MochiListRow(
                    title = "添加渠道",
                    subtitle = "接入自己的模型提供商",
                    chevron = true,
                    onClick = onAddProvider,
                )
            }
        }

        if (providers.loading) {
            MochiText(
                "正在读取渠道…",
                modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding),
                color = MochiTheme.colorScheme.onSurfaceVariant,
                style = MochiTheme.textStyles.footnote,
            )
        }
    }

    if (showDefaultPicker && ready != null && catalog != null) {
        ModelPickerSheet(
            catalog = catalog!!,
            current = catalog?.default ?: catalog?.effectiveSelection(),
            onSelect = { selection ->
                defaultSaving = true
                defaultError = null
                catalog = catalog?.copy(default = selection) ?: catalog
                scope.launch {
                    try {
                        ProviderController.setDefaultModel(ready, selection)
                        catalog = ProviderController.loadCatalog(ready)
                        ChatController.refreshCatalog()
                    } catch (t: Throwable) {
                        defaultError = "保存默认模型失败：${t.message ?: t.javaClass.simpleName}"
                    } finally {
                        defaultSaving = false
                    }
                }
            },
            onManage = { showDefaultPicker = false },
            onDismiss = { showDefaultPicker = false },
            title = "选择新对话默认模型",
        )
    }
}

private fun providerHost(provider: ProviderItem): String =
    provider.baseURL?.removePrefix("https://")?.removePrefix("http://")?.trimEnd('/') ?: provider.protocolLabel

@Composable
fun ProviderDetailScreen(
    provider: ProviderItem,
    ready: ReadyInfo?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDeleted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MochiTheme.colorScheme
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var testText by remember { mutableStateOf<String?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }

    MochiCompactTitleScaffold(
        title = provider.name,
        subtitle = "${provider.protocolLabel} · ${provider.models.size} 个模型",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HealthDot(provider.health)
                MochiText(
                    text = healthLabel(provider.health),
                    style = MochiTheme.textStyles.navTitle,
                    color = if (provider.health == "ready") colors.onSurface else colors.error,
                )
            }
            provider.error?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = colors.error)
            }
            MochiListSection {
                MochiListRow(title = "协议", value = provider.protocolLabel)
                MochiListRow(title = "Base URL", value = provider.baseURL ?: "—")
                MochiListRow(
                    title = "API Key",
                    value = when (provider.keyConfigured) {
                        true -> "已保存"
                        false -> "未设置"
                        null -> "无需"
                    },
                )
                MochiListRow(title = "状态", value = healthLabel(provider.health))
            }

            MochiText("模型列表", style = MochiTheme.textStyles.navTitle)
            provider.models.forEach { model ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(12.dp),
                ) {
                    MochiText(model.name, style = MochiTheme.textStyles.body)
                    MochiText(
                        model.id,
                        style = MochiTheme.textStyles.footnote,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (provider.models.isEmpty()) {
                MochiText("还没有模型", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
            }

            MochiButton(
                onClick = {
                    if (ready == null) {
                        testError = "引擎还没有运行"
                        return@MochiButton
                    }
                    busy = true
                    testText = null
                    testError = null
                    scope.launch {
                        try {
                            val discovered = ProviderController.discover(
                                ready = ready,
                                provider = provider.id,
                                baseURL = provider.baseURL,
                                api = provider.api ?: "openai-completions",
                                apiKey = "",
                            )
                            testText = "连接成功，发现 ${discovered.size} 个模型"
                        } catch (t: Throwable) {
                            testError = "连接失败：${t.message ?: t.javaClass.simpleName}"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                style = MochiButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MochiText(if (busy) "正在测试…" else "测试连接")
            }
            testText?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = colors.primary)
            }
            testError?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = colors.error)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MochiButton(
                    onClick = onEdit,
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("编辑")
                }
                MochiButton(
                    onClick = { confirmDelete = true },
                    style = MochiButtonStyle.Outlined,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("删除")
                }
            }
        }
    }

    if (confirmDelete) {
        MochiDialog(
            visible = true,
            onDismissRequest = { confirmDelete = false },
            title = "删除自建渠道？",
            message = "这会移除 ${provider.name} 的模型配置和保存的 API Key，进行中的对话不受影响。",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "删除",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        if (ready == null) {
                            testError = "引擎还没有运行"
                            return@MochiDialogAction
                        }
                        busy = true
                        scope.launch {
                            try {
                                ProviderController.deleteProvider(ready, provider.id)
                                ChatController.refreshCatalog()
                                onDeleted()
                            } catch (t: Throwable) {
                                testError = "删除失败：${t.message ?: t.javaClass.simpleName}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ),
            ),
        )
    }
}

private fun healthLabel(health: String): String = when (health) {
    "ready" -> "可用"
    "missingKey" -> "缺少 API Key"
    "inactive" -> "未启用"
    "misconfigured" -> "配置有问题"
    else -> health
}

@Composable
fun DeepSeekKeyScreen(
    ready: ReadyInfo?,
    onBack: () -> Unit,
    onSaved: () -> Unit = {},
) {
    val state by ProviderController.state.collectAsState()
    val scope = rememberCoroutineScope()
    val configured = state.snapshot?.official?.firstOrNull { it.provider == "deepseek-official" }?.configured
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ready?.port, ready?.token) {
        if (ready != null) ProviderController.refresh(ready)
    }

    MochiCompactTitleScaffold(
        title = "DeepSeek 官方 API",
        subtitle = "官方 API Key",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MochiText(
                "Key 只写入本机的 DSH 凭据库，不会写进日志或聊天记录。保存后新会话立即生效，不需要重启引擎。",
                style = MochiTheme.textStyles.footnote,
                color = MochiTheme.colorScheme.onSurfaceVariant,
            )
            MochiTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "sk-…",
                secure = true,
                enabled = !busy && ready != null,
                supportingText = when {
                    ready == null -> "引擎还没有运行"
                    configured == true -> "已配置；输入新 Key 可替换"
                    configured == false -> "未配置"
                    else -> "正在检查…"
                },
            )
            MochiButton(
                onClick = {
                    if (ready == null) return@MochiButton
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            ProviderController.saveDeepSeekKey(ready, key)
                            ChatController.refreshCatalog()
                            key = ""
                            onSaved()
                        } catch (t: Throwable) {
                            error = "保存失败：${t.message ?: t.javaClass.simpleName}"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = ready != null && key.isNotBlank() && !busy,
                style = MochiButtonStyle.Filled,
            ) {
                MochiText(if (busy) "保存中…" else "保存 Key")
            }
            error?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.error)
            }
        }
    }
}

@Composable
fun ProviderFormScreen(
    initial: ProviderItem?,
    ready: ReadyInfo?,
    onBack: () -> Unit,
    onSaved: (ProviderItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MochiTheme.colorScheme
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var api by remember { mutableStateOf(initial?.api ?: "openai-completions") }
    var baseURL by remember { mutableStateOf(initial?.baseURL.orEmpty()) }
    var apiKey by remember { mutableStateOf("") }
    var models by remember { mutableStateOf(initial?.models.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var discovered by remember { mutableStateOf<List<DiscoveredModel>>(emptyList()) }
    var discovering by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf<String?>(null) }
    var showManual by remember { mutableStateOf(false) }
    var manualId by remember { mutableStateOf("") }
    var manualName by remember { mutableStateOf("") }
    var manualContext by remember { mutableStateOf("") }
    var manualMax by remember { mutableStateOf("") }
    var manualImage by remember { mutableStateOf(true) }

    fun addModel(spec: ProviderModelSpec) {
        if (models.none { it.id == spec.id }) models = models + spec
    }

    val keyPlaceholder = if (initial?.keyConfigured == true) "已保存，留空保留原 Key" else "sk-…"

    MochiCompactTitleScaffold(
        title = if (initial == null) "添加渠道" else "编辑渠道",
        subtitle = if (initial == null) "自定义模型提供商" else initial.name,
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ready == null) {
                MochiText("引擎还没有运行，无法保存或发现模型。", color = colors.error)
                return@Column
            }
            MochiTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "渠道名称，例如 我的网关",
                singleLine = true,
                enabled = !busy,
            )
            MochiText("协议", style = MochiTheme.textStyles.navTitle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PROVIDER_PROTOCOLS.forEach { (id, label) ->
                    MochiChip(
                        label = label,
                        selected = api == id,
                        onClick = { api = id },
                        enabled = !busy,
                    )
                }
            }
            MochiTextField(
                value = baseURL,
                onValueChange = { baseURL = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "Base URL，例如 https://api.openai.com/v1",
                singleLine = true,
                enabled = !busy,
            )
            MochiTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = keyPlaceholder,
                secure = true,
                enabled = !busy,
            )
            if (initial?.keyConfigured == false) {
                MochiText("还没有保存 API Key。保存渠道后可在详情页继续测试。", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
            }

            MochiText("模型", style = MochiTheme.textStyles.navTitle)
            if (models.isEmpty()) {
                MochiText("还没有添加模型。可以「发现模型」或手动添加。", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
            }
            models.forEach { model ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        MochiText(model.name, style = MochiTheme.textStyles.body)
                        MochiText(model.id, style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                    MochiButton(
                        onClick = { models = models.filterNot { it.id == model.id } },
                        style = MochiButtonStyle.Text,
                        enabled = !busy,
                    ) {
                        MochiText("移除")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MochiButton(
                    onClick = {
                        discoverError = null
                        if (baseURL.isBlank()) {
                            discoverError = "先填写 Base URL"
                            return@MochiButton
                        }
                        if (initial == null && apiKey.isBlank()) {
                            discoverError = "新渠道需要先填写 API Key 才能发现模型"
                            return@MochiButton
                        }
                        discovering = true
                        scope.launch {
                            try {
                                val found = if (initial != null && apiKey.isBlank()) {
                                    ProviderController.discover(
                                        ready = ready,
                                        provider = initial.id,
                                        baseURL = baseURL,
                                        api = api,
                                        apiKey = "",
                                    )
                                } else {
                                    ProviderController.discover(
                                        ready = ready,
                                        provider = initial?.id,
                                        baseURL = baseURL,
                                        api = api,
                                        apiKey = apiKey,
                                    )
                                }
                                discovered = found
                                if (found.isEmpty()) discoverError = "没有发现模型，检查 Base URL 和协议"
                            } catch (t: Throwable) {
                                discoverError = "发现失败：${t.message ?: t.javaClass.simpleName}"
                            } finally {
                                discovering = false
                            }
                        }
                    },
                    enabled = !busy && !discovering,
                    style = MochiButtonStyle.Tonal,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText(if (discovering) "发现中…" else "发现模型")
                }
                MochiButton(
                    onClick = { showManual = true },
                    enabled = !busy,
                    style = MochiButtonStyle.Outlined,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("手动添加")
                }
            }
            discoverError?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = colors.error)
            }
            if (discovered.isNotEmpty()) {
                MochiText("发现的模型", style = MochiTheme.textStyles.navTitle)
                discovered.forEach { model ->
                    val exists = models.any { it.id == model.id }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceContainer)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            MochiText(model.name.ifBlank { model.id }, style = MochiTheme.textStyles.body)
                            MochiText(model.id, style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant, maxLines = 1)
                        }
                        MochiButton(
                            onClick = { addModel(model.toSpec()) },
                            enabled = !exists && !busy,
                            style = MochiButtonStyle.Text,
                        ) {
                            MochiText(if (exists) "已添加" else "添加")
                        }
                    }
                }
            }

            error?.let {
                MochiText(it, style = MochiTheme.textStyles.footnote, color = colors.error)
            }
            MochiButton(
                onClick = {
                    error = null
                    if (name.isBlank()) {
                        error = "请填写渠道名称"
                        return@MochiButton
                    }
                    if (baseURL.isBlank()) {
                        error = "请填写 Base URL"
                        return@MochiButton
                    }
                    if (models.isEmpty()) {
                        error = "至少添加一个模型"
                        return@MochiButton
                    }
                    busy = true
                    scope.launch {
                        try {
                            val saved = ProviderController.saveProvider(
                                ready = ready,
                                id = initial?.id,
                                name = name.trim(),
                                api = api,
                                baseURL = baseURL.trim(),
                                apiKey = apiKey.trim(),
                                models = models,
                            )
                            ChatController.refreshCatalog()
                            onSaved(saved)
                        } catch (t: Throwable) {
                            error = "保存失败：${t.message ?: t.javaClass.simpleName}"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                style = MochiButtonStyle.Filled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MochiText(if (busy) "保存中…" else "保存渠道")
            }
        }
    }

    if (showManual) {
        MochiDialog(
            visible = true,
            onDismissRequest = {
                showManual = false
                manualId = ""
                manualName = ""
                manualContext = ""
                manualMax = ""
            },
            title = "手动添加模型",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "添加",
                    role = MochiDialogActionRole.Primary,
                    enabled = manualId.isNotBlank(),
                    onClick = {
                        addModel(
                            ProviderModelSpec(
                                id = manualId.trim(),
                                name = manualName.trim().ifBlank { manualId.trim() },
                                contextWindow = manualContext.toIntOrNull(),
                                maxTokens = manualMax.toIntOrNull(),
                                input = if (manualImage) listOf("text", "image") else listOf("text"),
                            ),
                        )
                    },
                ),
            ),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MochiTextField(manualId, { manualId = it }, Modifier.fillMaxWidth(), placeholder = "模型 ID，必填")
                MochiTextField(manualName, { manualName = it }, Modifier.fillMaxWidth(), placeholder = "显示名称（可选）")
                MochiTextField(manualContext, { manualContext = it }, Modifier.fillMaxWidth(), placeholder = "上下文窗口（可选）")
                MochiTextField(manualMax, { manualMax = it }, Modifier.fillMaxWidth(), placeholder = "最大输出 token（可选）")
                MochiChip(
                    label = "支持图片输入",
                    selected = manualImage,
                    onClick = { manualImage = !manualImage },
                )
            }
        }
    }
}
