package dev.adbgateway.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostMotion
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ui.theme.copyToClipboard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private data class AppFunctionEntry(
    val packageName: String,
    val functionId: String,
    val description: String,
    val schemaSummary: String,
    val isBuiltinDemo: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppFunctionsScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val prettyJson = remember { Json { prettyPrint = true } }

    var loading by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf(true) }
    var functions by remember { mutableStateOf<List<AppFunctionEntry>>(emptyList()) }
    var rawOutput by remember { mutableStateOf("") }
    var loadError by remember { mutableStateOf<String?>(null) }
    var expandRaw by remember { mutableStateOf(false) }

    var selectedFunction by remember { mutableStateOf<AppFunctionEntry?>(null) }
    var paramsInput by remember { mutableStateOf("{}") }
    var calling by remember { mutableStateOf(false) }
    var callResultText by remember { mutableStateOf<String?>(null) }

    fun loadFunctions() {
        loading = true
        loadError = null
        scope.launch {
            runCatching {
                app.capabilitiesProvider.listAppFunctions()
            }.onSuccess { obj ->
                available = obj["available"]?.jsonPrimitive?.booleanOrNull ?: true
                rawOutput = obj["raw"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: true
                val parsed = obj["functions"]?.jsonArray?.mapNotNull { el ->
                    val item = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val pkg = item["package_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val fnId = item["function_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    AppFunctionEntry(
                        packageName = pkg,
                        functionId = fnId,
                        description = item["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        schemaSummary = item["schema_summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        isBuiltinDemo = item["is_builtin_demo"]?.jsonPrimitive?.booleanOrNull
                            ?: (pkg == "dev.adbgateway")
                    )
                }.orEmpty()
                functions = parsed
                if (!ok && parsed.isEmpty()) {
                    loadError = obj["error"]?.jsonPrimitive?.contentOrNull ?: "读取 AppFunctions 失败"
                }
            }.onFailure { err ->
                loadError = err.message ?: "读取 AppFunctions 异常"
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        loadFunctions()
    }

    val grouped = remember(functions) {
        functions.groupBy { it.packageName }.toSortedMap(
            compareByDescending<String> { it == "dev.adbgateway" }.thenBy { it }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("AppFunctions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { loadFunctions() }, enabled = !loading) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新"
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!available) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = GhostShapes.GroupCard,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "系统 AppFunctions 桥接不可用",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "第三方应用函数发现需 Android 16+ 与 Shizuku 授权；内置诊断函数仍可实测。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
            }

            if (!loadError.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = GhostShapes.GroupCard,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = loadError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            if (loading && functions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "正在扫描设备应用函数…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (grouped.isEmpty()) {
                SettingsGroupCard {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text("未发现可用的 AppFunctions") },
                        supportingContent = { Text("请确认 Shizuku 已授权并点击右上角刷新重试。") }
                    )
                }
            } else {
                grouped.forEach { (pkg, entries) ->
                    val isDemo = entries.any { it.isBuiltinDemo } || pkg == "dev.adbgateway"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = pkg,
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = GhostShapes.Pill,
                            color = if (isDemo) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {
                            Text(
                                text = if (isDemo) "内置诊断演示" else "第三方应用",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDemo) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    SettingsGroupCard {
                        entries.forEachIndexed { idx, fn ->
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = {
                                    Text(
                                        text = fn.functionId,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        if (fn.description.isNotBlank()) {
                                            Text(
                                                text = fn.description,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (fn.schemaSummary.isNotBlank()) {
                                            Text(
                                                text = fn.schemaSummary,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                },
                                trailingContent = {
                                    FilledTonalButton(
                                        onClick = {
                                            selectedFunction = fn
                                            paramsInput = "{}"
                                            callResultText = null
                                        }
                                    ) {
                                        Text("测试")
                                    }
                                }
                            )
                            if (idx < entries.lastIndex) {
                                GhostGroupDivider()
                            }
                        }
                    }
                }
            }

            // Collapsible raw cmd app_function output for power users
            SettingsSectionHeader("调试")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable { expandRaw = !expandRaw },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("原始输出") },
                    supportingContent = {
                        Text(if (expandRaw) "点击收起 cmd app_function 输出" else "点击查看 cmd app_function 原始输出")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
                AnimatedVisibility(visible = expandRaw, enter = GhostMotion.expandEnter(), exit = GhostMotion.collapseExit()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = rawOutput.ifBlank { "(空)" },
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (rawOutput.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = {
                                            copyToClipboard(ctx, "AppFunctions raw", rawOutput)
                                            scope.launch { snackbarHostState.showSnackbar("已复制原始输出") }
                                        }
                                    ) {
                                        Text("复制")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    val activeFn = selectedFunction
    if (activeFn != null) {
        AlertDialog(
            onDismissRequest = { if (!calling) selectedFunction = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = activeFn.functionId,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeFn.packageName,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (activeFn.description.isNotBlank()) {
                        Text(
                            text = activeFn.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        value = paramsInput,
                        onValueChange = { paramsInput = it },
                        label = { Text("JSON 参数（可选）") },
                        placeholder = { Text("{}") },
                        minLines = 2,
                        maxLines = 5,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (callResultText != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = GhostShapes.InnerCard,
                            color = MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp, max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = callResultText.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !calling,
                    onClick = {
                        calling = true
                        scope.launch {
                            val trimmed = paramsInput.trim().takeIf { it.isNotEmpty() && it != "{}" }
                            runCatching {
                                app.capabilitiesProvider.callAppFunction(
                                    packageName = activeFn.packageName,
                                    functionId = activeFn.functionId,
                                    paramsJson = trimmed
                                )
                            }.onSuccess { result: JsonObject ->
                                callResultText = runCatching {
                                    prettyJson.encodeToString(JsonObject.serializer(), result)
                                }.getOrElse { result.toString() }
                            }.onFailure { err ->
                                callResultText = "调用失败：${err.message ?: err.javaClass.simpleName}"
                            }
                            calling = false
                        }
                    }
                ) {
                    if (calling) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("执行")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (callResultText != null) {
                        TextButton(
                            onClick = {
                                copyToClipboard(ctx, "AppFunction result", callResultText.orEmpty())
                                scope.launch { snackbarHostState.showSnackbar("已复制返回结果") }
                            }
                        ) {
                            Text("复制结果")
                        }
                    }
                    TextButton(
                        enabled = !calling,
                        onClick = { selectedFunction = null }
                    ) {
                        Text("关闭")
                    }
                }
            }
        )
    }
}
