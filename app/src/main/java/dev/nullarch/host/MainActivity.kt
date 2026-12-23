package dev.nullarch.host

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.nullarch.host.data.HostDatabase
import dev.nullarch.host.data.ProjectEntity
import dev.nullarch.host.deploy.DeploymentConfig
import dev.nullarch.host.deploy.GitHubRepoClient
import dev.nullarch.host.deploy.ProjectAnalyzer
import dev.nullarch.host.runtime.CloudflareTunnelManager
import dev.nullarch.host.runtime.RelayAgentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val database by lazy { HostDatabase.get(this) }
    private var importedConfig by mutableStateOf<DeploymentConfig?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        acceptSharedConfiguration(intent)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        startHostingService(0)
        setContent {
            MaterialTheme {
                HostApp(
                    projectsFlow = database.projectDao().observeAll(),
                    importedConfig = importedConfig,
                    onImportConsumed = { importedConfig = null },
                    onSaveProject = { config ->
                        lifecycleScope.launch {
                            database.projectDao().insert(
                                ProjectEntity(
                                    name = config.projectName,
                                    repositoryUrl = config.repositoryUrl,
                                    category = config.category,
                                    detectedStack = config.detectedStack,
                                    buildCommand = config.buildCommand,
                                    startCommand = config.startCommand,
                                    port = config.port,
                                    envJson = DeploymentConfig.envToJson(config.env),
                                    localPath = config.localPath,
                                    analysisJson = config.toJson()
                                )
                            )
                        }
                    },
                    onStart = { project -> startProject(project) },
                    onStop = { id -> stopProject(id) },
                    onDelete = { id -> lifecycleScope.launch { database.projectDao().delete(id) } },
                    onBatterySettings = ::openBatterySettings,
                    onOpenProject = ::openProjectPort,
                    onShareConfig = ::shareConfig,
                    onSaveTunnelToken = { token -> CloudflareTunnelManager.saveToken(this, token) },
                    onStartTunnel = ::startTunnel,
                    onStopTunnel = ::stopTunnel,
                    tunnelTokenSaved = CloudflareTunnelManager.hasToken(this),
                    onSaveRelayConfig = { url, site, token, port -> RelayAgentManager.saveConfig(this, url, site, token, port) },
                    onStartRelay = ::startRelay,
                    onStopRelay = ::stopRelay,
                    relayConfigured = RelayAgentManager.hasConfig(this)
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptSharedConfiguration(intent)
    }

    private fun acceptSharedConfiguration(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        importedConfig = runCatching { DeploymentConfig.fromJson(text) }.getOrNull()
    }

    private fun shareConfig(config: DeploymentConfig) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "NullarcHost deployment configuration")
            putExtra(Intent.EXTRA_TEXT, config.toJson())
        }
        startActivity(Intent.createChooser(sendIntent, "Экспорт конфигурации"))
    }

    private fun startHostingService(count: Int) {
        val serviceIntent = Intent(this, HostingForegroundService::class.java)
            .setAction(HostingForegroundService.ACTION_START)
            .putExtra(HostingForegroundService.EXTRA_ACTIVE_COUNT, count)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent) else startService(serviceIntent)
    }

    private fun startProject(project: ProjectEntity) {
        val config = runCatching { DeploymentConfig.fromJson(project.analysisJson) }.getOrNull()
        val launch = Intent(this, HostingForegroundService::class.java)
            .setAction(HostingForegroundService.ACTION_START_PROJECT)
            .putExtra(HostingForegroundService.EXTRA_ID, project.id)
            .putExtra(HostingForegroundService.EXTRA_PATH, project.localPath)
            .putExtra(HostingForegroundService.EXTRA_STACK, project.detectedStack)
            .putExtra(HostingForegroundService.EXTRA_BUILD, project.buildCommand)
            .putExtra(HostingForegroundService.EXTRA_COMMAND, project.startCommand)
            .putExtra(HostingForegroundService.EXTRA_ENV, config?.let { DeploymentConfig.envToJson(it.env) } ?: "[]")
            .putExtra(HostingForegroundService.EXTRA_PORT, project.port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(launch) else startService(launch)
    }

    private fun stopProject(id: Long) {
        val stop = Intent(this, HostingForegroundService::class.java)
            .setAction(HostingForegroundService.ACTION_STOP_PROJECT)
            .putExtra(HostingForegroundService.EXTRA_ID, id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(stop) else startService(stop)
    }

    private fun startTunnel() {
        val intent = Intent(this, HostingForegroundService::class.java)
            .setAction(HostingForegroundService.ACTION_START_TUNNEL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun stopTunnel() {
        val intent = Intent(this, HostingForegroundService::class.java)
            .setAction(HostingForegroundService.ACTION_STOP_TUNNEL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun startRelay() {
        val intent = Intent(this, HostingForegroundService::class.java).setAction(HostingForegroundService.ACTION_START_RELAY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun stopRelay() {
        val intent = Intent(this, HostingForegroundService::class.java).setAction(HostingForegroundService.ACTION_STOP_RELAY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun openProjectPort(project: ProjectEntity) {
        val host = LocalNetworkAddress.ipv4(this) ?: "127.0.0.1"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("http://$host:${project.port}"))
        runCatching { startActivity(intent) }
    }

    private fun openBatterySettings() {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !power.isIgnoringBatteryOptimizations(packageName)) {
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }.onFailure {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        } else {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}

private val projectCategories = listOf(
    "Telegram Bot",
    "Telegram Mini App",
    "Веб-сайт / Лендинг",
    "Маркетплейс / Онлайн-магазин",
    "Custom Backend API"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HostApp(
    projectsFlow: Flow<List<ProjectEntity>>,
    importedConfig: DeploymentConfig?,
    onImportConsumed: () -> Unit,
    onSaveProject: (DeploymentConfig) -> Unit,
    onStart: (ProjectEntity) -> Unit,
    onStop: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onBatterySettings: () -> Unit,
    onOpenProject: (ProjectEntity) -> Unit,
    onShareConfig: (DeploymentConfig) -> Unit,
    onSaveTunnelToken: (String) -> Unit,
    onStartTunnel: () -> Unit,
    onStopTunnel: () -> Unit,
    tunnelTokenSaved: Boolean,
    onSaveRelayConfig: (String, String, String, Int) -> Unit,
    onStartRelay: () -> Unit,
    onStopRelay: () -> Unit,
    relayConfigured: Boolean
) {
    var tab by remember { mutableStateOf("servers") }
    var category by remember { mutableStateOf(projectCategories.first()) }
    var repositoryUrl by remember { mutableStateOf("") }
    var projectName by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<DeploymentConfig?>(null) }
    var inspecting by remember { mutableStateOf(false) }
    var inspectionError by remember { mutableStateOf<String?>(null) }
    var selectedLogs by remember { mutableStateOf<ProjectEntity?>(null) }
    var selectedLogText by remember { mutableStateOf("") }
    var tunnelToken by remember { mutableStateOf("") }
    var tunnelMessage by remember { mutableStateOf("") }
    var relayUrl by remember { mutableStateOf("https://relay.example.com") }
    var relaySiteId by remember { mutableStateOf("my-phone") }
    var relayToken by remember { mutableStateOf("") }
    var relayPort by remember { mutableStateOf("8080") }
    var relayMessage by remember { mutableStateOf("") }
    var relaySaved by remember { mutableStateOf(relayConfigured) }
    val projects by projectsFlow.collectAsState(initial = emptyList())
    val context = LocalContext.current
    var stats by remember { mutableStateOf(DeviceStats(0f, 0, 0)) }
    var lanAddress by remember { mutableStateOf(LocalNetworkAddress.ipv4(context)) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val monitor = DeviceMonitor(context)
        while (true) {
            stats = monitor.read()
            lanAddress = LocalNetworkAddress.ipv4(context)
            delay(3000)
        }
    }

    LaunchedEffect(importedConfig) {
        importedConfig?.let { imported ->
            draft = imported
            projectName = imported.projectName
            repositoryUrl = imported.repositoryUrl
            category = imported.category
            tab = "deploy"
            onImportConsumed()
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("NullarcHost") }) }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == "servers") {
                    Button(onClick = { tab = "servers" }, modifier = Modifier.weight(1f)) { Text("Мои серверы") }
                } else {
                    OutlinedButton(onClick = { tab = "servers" }, modifier = Modifier.weight(1f)) { Text("Мои серверы") }
                }
                if (tab == "deploy") {
                    Button(onClick = { tab = "deploy" }, modifier = Modifier.weight(1f)) { Text("Деплой") }
                } else {
                    OutlinedButton(onClick = { tab = "deploy" }, modifier = Modifier.weight(1f)) { Text("Деплой") }
                }
            }
            Spacer(Modifier.height(10.dp))

            if (tab == "deploy") {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text("Анализ GitHub", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Архив публичного репозитория скачивается и анализируется локально.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Категория проекта", style = MaterialTheme.typography.titleMedium)
                    }
                    items(projectCategories) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable { category = item },
                            colors = CardDefaults.cardColors(
                                containerColor = if (category == item) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surface
                            )
                        ) {
                            Text(item, Modifier.padding(12.dp))
                        }
                    }
                    item {
                        OutlinedTextField(
                            value = projectName,
                            onValueChange = { value -> projectName = value; draft = draft?.copy(projectName = value) },
                            label = { Text("Название проекта") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = repositoryUrl,
                            onValueChange = { value -> repositoryUrl = value; draft = draft?.copy(repositoryUrl = value) },
                            label = { Text("Ссылка на GitHub") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Button(
                            onClick = {
                                inspecting = true
                                inspectionError = null
                                draft = null
                                scope.launch {
                                    try {
                                        val snapshot = GitHubRepoClient(context).download(repositoryUrl.trim())
                                        draft = withContext(Dispatchers.Default) {
                                            ProjectAnalyzer().analyze(snapshot, repositoryUrl.trim(), category, projectName.trim())
                                        }
                                    } catch (error: Exception) {
                                        inspectionError = error.message ?: "Не удалось проанализировать репозиторий"
                                    } finally {
                                        inspecting = false
                                    }
                                }
                            },
                            enabled = !inspecting && projectName.isNotBlank() && repositoryUrl.startsWith("https://github.com/"),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (inspecting) "Скачивание и анализ…" else "Скачать и проанализировать")
                        }
                        if (inspecting) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Загрузка архива GitHub и разбор манифестов…", style = MaterialTheme.typography.bodySmall)
                        }
                        inspectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }

                    draft?.let { config ->
                        item {
                            Divider()
                            Text("Автоконфигурация", style = MaterialTheme.typography.titleLarge)
                            Text("Стек: ${config.detectedStack}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Файлы: ${config.detectedFiles.joinToString().ifBlank { "манифесты не найдены" }}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedTextField(
                                value = config.buildCommand,
                                onValueChange = { value -> draft = draft?.copy(buildCommand = value) },
                                label = { Text("Команда подготовки") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = config.startCommand,
                                onValueChange = { value -> draft = draft?.copy(startCommand = value) },
                                label = { Text("Команда запуска") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = config.port.toString(),
                                onValueChange = { value ->
                                    val port = value.toIntOrNull()
                                    if (port != null && port in 1..65535) draft = draft?.copy(port = port)
                                },
                                label = { Text("Порт (1–65535)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("Переменные окружения (.env)", style = MaterialTheme.typography.titleMedium)
                            if (config.env.isEmpty()) Text("Файл .env.example не обнаружен.")
                        }
                        items(config.env, key = { it.name }) { variable ->
                            OutlinedTextField(
                                value = variable.value,
                                onValueChange = { value ->
                                    draft = draft?.let { current ->
                                        current.copy(env = current.env.map { entry ->
                                            if (entry.name == variable.name) entry.copy(value = value) else entry
                                        })
                                    }
                                },
                                label = { Text(variable.name + if (variable.required) " · обязательно" else "") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                        item {
                            if (config.aiAdvice.isNotBlank()) {
                                Text("Примечания анализатора", style = MaterialTheme.typography.titleMedium)
                                Text(config.aiAdvice, style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(
                                onClick = { onShareConfig(draft ?: config) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Экспорт JSON через Android Share") }
                            Button(
                                onClick = { draft?.let(onSaveProject); draft = null; tab = "servers" },
                                enabled = draft != null,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Сохранить конфигурацию локально") }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().imePadding(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text("Мониторинг устройства", style = MaterialTheme.typography.titleLarge)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Локальная сеть", style = MaterialTheme.typography.titleMedium)
                                Text(if (lanAddress != null) "IP устройства: $lanAddress" else "Wi-Fi/LAN IPv4 не обнаружен")
                                Text("Проекты должны слушать 0.0.0.0, а не только localhost.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Внешний доступ · Cloudflare Tunnel", style = MaterialTheme.typography.titleMedium)
                                Text(if (tunnelTokenSaved) "Tunnel Token сохранён в зашифрованном хранилище Android." else "Вставьте Tunnel Token из Cloudflare Zero Trust → Networks → Tunnels.", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(value = tunnelToken, onValueChange = { tunnelToken = it }, label = { Text("Cloudflare Tunnel Token") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        runCatching { onSaveTunnelToken(tunnelToken); tunnelToken = ""; tunnelMessage = "Токен сохранён защищённо." }
                                            .onFailure { tunnelMessage = it.message ?: "Ошибка сохранения токена." }
                                    }, enabled = tunnelToken.isNotBlank(), modifier = Modifier.weight(1f)) { Text("Сохранить токен") }
                                    Button(onClick = onStartTunnel, enabled = tunnelTokenSaved, modifier = Modifier.weight(1f)) { Text("Запустить") }
                                }
                                OutlinedButton(onClick = onStopTunnel, modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
                                if (tunnelMessage.isNotBlank()) Text(tunnelMessage, style = MaterialTheme.typography.bodySmall)
                                Text("В панели Cloudflare заранее настройте Public Hostname и Service на http://localhost:ПОРТ проекта. Токен даёт право подключать туннель — не передавайте его другим.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Собственный Relay Gateway", style = MaterialTheme.typography.titleMedium)
                                Text(if (relaySaved) "Настройки Relay сохранены в защищённом хранилище." else "Подключите телефон к собственному публичному Gateway. Сайты продолжают выполняться на телефоне.", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(value = relayUrl, onValueChange = { relayUrl = it }, label = { Text("Gateway URL (HTTPS)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                OutlinedTextField(value = relaySiteId, onValueChange = { relaySiteId = it }, label = { Text("Site ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                OutlinedTextField(value = relayToken, onValueChange = { relayToken = it }, label = { Text("Relay Agent Token") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 3)
                                OutlinedTextField(value = relayPort, onValueChange = { relayPort = it.filter(Char::isDigit).take(5) }, label = { Text("Локальный порт сайта") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        runCatching {
                                            onSaveRelayConfig(relayUrl, relaySiteId, relayToken, relayPort.toInt())
                                            relayToken = ""; relaySaved = true; relayMessage = "Настройки Relay сохранены."
                                        }.onFailure { relayMessage = it.message ?: "Ошибка сохранения настроек." }
                                    }, enabled = relayUrl.isNotBlank() && relaySiteId.isNotBlank() && relayToken.isNotBlank() && (relayPort.toIntOrNull() ?: 0) in 1..65535, modifier = Modifier.weight(1f)) { Text("Сохранить") }
                                    Button(onClick = onStartRelay, enabled = relaySaved, modifier = Modifier.weight(1f)) { Text("Подключить") }
                                }
                                OutlinedButton(onClick = onStopRelay, modifier = Modifier.fillMaxWidth()) { Text("Отключить") }
                                if (relayMessage.isNotBlank()) Text(relayMessage, style = MaterialTheme.typography.bodySmall)
                                Text("Gateway должен быть доступен по HTTPS/WSS, а сайт на телефоне — уже запущен на указанном порту. Токен не публикуйте.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item { MetricCard("CPU приложения", stats.cpuPercent / 100f, stats.cpuPercent.asPercent()) }
                    item { MetricCard("Использование RAM устройства", stats.ramPercent / 100f, "${stats.usedRamMb} / ${stats.totalRamMb} MB") }
                    item {
                        OutlinedButton(onClick = onBatterySettings, modifier = Modifier.fillMaxWidth()) { Text("Исключение из энергосбережения") }
                        Text("Мои серверы · ${projects.size}", style = MaterialTheme.typography.titleLarge)
                        if (projects.isEmpty()) Text("Проектов пока нет. Добавьте GitHub-репозиторий.", Modifier.padding(vertical = 16.dp))
                    }
                    items(projects, key = { it.id }) { project ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(project.name, style = MaterialTheme.typography.titleMedium)
                                Text(project.category, style = MaterialTheme.typography.bodySmall)
                                Text(project.repositoryUrl, style = MaterialTheme.typography.bodySmall)
                                Text("Стек: ${project.detectedStack} · порт ${project.port}")
                                Text("Статус: ${project.status}")
                                if (project.status == "RUNNING") {
                                    val address = LocalNetworkAddress.ipv4(context)
                                    Text(if (address != null) "В сети: http://$address:${project.port}" else "В сети: IP недоступен")
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { if (project.status == "RUNNING" || project.status == "STARTING") onStop(project.id) else onStart(project) }, modifier = Modifier.weight(1f)) { Text(if (project.status == "RUNNING") "Стоп" else "Старт") }
                                    OutlinedButton(onClick = {
                                        selectedLogs = project
                                        val logFile = java.io.File(context.filesDir, "logs/project_${project.id}.log")
                                        selectedLogText = if (logFile.isFile) logFile.readText().takeLast(12000) else "Логов пока нет."
                                    }, modifier = Modifier.weight(1f)) { Text("Логи") }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (project.status == "RUNNING") OutlinedButton(onClick = { onOpenProject(project) }, modifier = Modifier.weight(1f)) { Text("Открыть в сети") }
                                    OutlinedButton(onClick = { onDelete(project.id) }, modifier = Modifier.weight(1f)) { Text("Удалить") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedLogs?.let { project ->
        AlertDialog(
            onDismissRequest = { selectedLogs = null },
            title = { Text("Логи · ${project.name}") },
            text = {
                Text(selectedLogText, style = MaterialTheme.typography.bodySmall)
            },
            confirmButton = { Button(onClick = { selectedLogs = null }) { Text("Закрыть") } }
        )
    }
}

@Composable
private fun MetricCard(title: String, progress: Float, value: String) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title)
                Text(value, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
    }
}