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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.nullarch.host.data.HostDatabase
import dev.nullarch.host.data.ProjectEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val database by lazy { HostDatabase.get(this) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        startHostingService(0)
        setContent {
            MaterialTheme {
                HostApp(database.projectDao().observeAll(),
                    onAddProject = { name, url, category -> lifecycleScope.launch { database.projectDao().insert(ProjectEntity(name = name, repositoryUrl = url, category = category)) } },
                    onStart = { id -> lifecycleScope.launch {
                        database.projectDao().updateStatus(id, "RUNNING")
                        val count = database.projectDao().observeAll()
                        startHostingService(1)
                    } },
                    onStop = { id -> lifecycleScope.launch { database.projectDao().updateStatus(id, "STOPPED"); startHostingService(0) } },
                    onDelete = { id -> lifecycleScope.launch { database.projectDao().delete(id) } },
                    onBatterySettings = ::openBatterySettings
                )
            }
        }
    }
    private fun startHostingService(count: Int) {
        val intent = Intent(this, HostingForegroundService::class.java).setAction(HostingForegroundService.ACTION_START)
            .putExtra(HostingForegroundService.EXTRA_ACTIVE_COUNT, count)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }
    private fun openBatterySettings() {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !power.isIgnoringBatteryOptimizations(packageName)) {
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                .onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        } else startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}
private val categories = listOf("Telegram Bot", "Telegram Mini App", "Веб-сайт / Лендинг", "Маркетплейс / Онлайн-магазин", "Custom Backend API")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HostApp(
    projectsFlow: Flow<List<ProjectEntity>>, onAddProject: (String, String, String) -> Unit,
    onStart: (Long) -> Unit, onStop: (Long) -> Unit, onDelete: (Long) -> Unit, onBatterySettings: () -> Unit
) {
    var tab by remember { mutableStateOf("servers") }
    var category by remember { mutableStateOf(categories.first()) }
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf<ProjectEntity?>(null) }
    val projects by projectsFlow.collectAsState(initial = emptyList())
    var stats by remember { mutableStateOf(DeviceStats(0f, 0, 0)) }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val monitor = DeviceMonitor(context)
        while (true) { stats = monitor.read(); delay(1500) }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("NullarcHost") }) }) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { tab = "servers" }, modifier = Modifier.weight(1f)) { Text("Мои серверы") }
                OutlinedButton(onClick = { tab = "deploy" }, modifier = Modifier.weight(1f)) { Text("Новый проект") }
            }
            Spacer(Modifier.height(12.dp))
            if (tab == "deploy") {
                Text("Категория проекта", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                categories.forEach { item ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { category = item },
                        colors = CardDefaults.cardColors(containerColor = if (category == item) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
                        Text(item, Modifier.padding(14.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(name, { name = it }, label = { Text("Название проекта") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("Ссылка на GitHub") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { onAddProject(name.trim(), url.trim(), category); name = ""; url = ""; tab = "servers" },
                    enabled = name.isNotBlank() && url.startsWith("https://github.com/"), modifier = Modifier.fillMaxWidth()) { Text("Добавить в локальные проекты") }
            } else {
                Text("Мониторинг устройства", style = MaterialTheme.typography.titleLarge)
                MetricCard("CPU приложения", stats.cpuPercent / 100f, stats.cpuPercent.asPercent())
                MetricCard("Использование RAM устройства", stats.ramPercent / 100f, "${stats.usedRamMb} / ${stats.totalRamMb} MB")
                OutlinedButton(onClick = onBatterySettings, modifier = Modifier.fillMaxWidth()) { Text("Исключение из энергосбережения") }
                Spacer(Modifier.height(10.dp))
                Text("Мои серверы · ${projects.size}", style = MaterialTheme.typography.titleLarge)
                if (projects.isEmpty()) Text("Проектов пока нет. Добавьте GitHub-репозиторий.", Modifier.padding(vertical = 16.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(projects, key = { it.id }) { project ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp)) {
                                Text(project.name, style = MaterialTheme.typography.titleMedium)
                                Text(project.category, style = MaterialTheme.typography.bodySmall)
                                Text(project.repositoryUrl, style = MaterialTheme.typography.bodySmall)
                                Text("Статус: ${project.status}")
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { if (project.status == "RUNNING") onStop(project.id) else onStart(project.id) }) { Text(if (project.status == "RUNNING") "Стоп" else "Старт") }
                                    OutlinedButton(onClick = { logs = project }) { Text("Логи") }
                                    OutlinedButton(onClick = { onDelete(project.id) }) { Text("Удалить") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    logs?.let { project ->
        AlertDialog(onDismissRequest = { logs = null }, title = { Text("Логи · ${project.name}") },
            text = { Text("Проект сохранён локально. Поток stdout/stderr будет подключён вместе с движком исполнения на следующей вехе.") },
            confirmButton = { Button(onClick = { logs = null }) { Text("Закрыть") } })
    }
}
@Composable
private fun MetricCard(title: String, progress: Float, value: String) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(title); Text(value, style = MaterialTheme.typography.labelLarge) }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
