package com.jackinatox.android.composestarter

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.AvailabilityException
import com.google.android.gms.wearable.Wearable
import com.jackinatox.android.composestarter.data.ConfigSender
import com.jackinatox.android.composestarter.ui.theme.CompanionAppTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "CompanionApp"

class MainViewModel : ViewModel() {
    var url by mutableStateOf("http://")
    var apiKey by mutableStateOf("")
    var isSending by mutableStateOf(false)

    val logs = mutableStateListOf<LogEntry>()

    data class LogEntry(val time: String, val level: LogLevel, val message: String)
    enum class LogLevel { INFO, SUCCESS, WARNING, ERROR }

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    private fun log(level: LogLevel, message: String) {
        val entry = LogEntry(timeFormat.format(Date()), level, message)
        logs.add(0, entry) // newest first
        val logFn = when (level) {
            LogLevel.ERROR -> { msg: String -> Log.e(TAG, msg) }
            LogLevel.WARNING -> { msg: String -> Log.w(TAG, msg) }
            else -> { msg: String -> Log.i(TAG, msg) }
        }
        logFn("[${level.name}] $message")
    }

    fun clearLogs() = logs.clear()

    fun checkWearableStatus(context: android.content.Context) {
        viewModelScope.launch {
            log(LogLevel.INFO, "--- Wearable Status Check ---")

            // 1. Google Play Services availability
            val dataClient = Wearable.getDataClient(context)
            val available = try {
                GoogleApiAvailability.getInstance().checkApiAvailability(dataClient).await()
                true
            } catch (e: AvailabilityException) {
                log(LogLevel.ERROR, "Wearable API NOT available: ${e.message}")
                false
            } catch (e: Exception) {
                log(
                    LogLevel.ERROR,
                    "API availability check threw: ${e::class.simpleName}: ${e.message}"
                )
                false
            }

            if (available) {
                log(LogLevel.SUCCESS, "Wearable Data Layer API is available")
            } else {
                log(
                    LogLevel.WARNING,
                    "Wearable Data Layer API is NOT available — no Wear OS support or Google Play Services missing"
                )
                return@launch
            }

            // 2. Connected nodes
            try {
                val nodeClient = Wearable.getNodeClient(context)
                val nodes = nodeClient.connectedNodes.await()
                if (nodes.isEmpty()) {
                    log(
                        LogLevel.WARNING,
                        "No connected Wear OS nodes found (watch not paired/nearby?)"
                    )
                } else {
                    log(LogLevel.SUCCESS, "Connected nodes: ${nodes.size}")
                    nodes.forEach { node ->
                        log(
                            LogLevel.INFO,
                            "  Node: '${node.displayName}' id=${node.id} nearby=${node.isNearby}"
                        )
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to list nodes: ${e::class.simpleName}: ${e.message}")
            }

            // 3. Capability check (optional info)
            try {
                val capabilityClient = Wearable.getCapabilityClient(context)
                val caps = capabilityClient.getAllCapabilities(0).await()
                if (caps.isEmpty()) {
                    log(LogLevel.INFO, "No capabilities advertised by connected nodes")
                } else {
                    log(LogLevel.INFO, "Capabilities found: ${caps.keys.joinToString()}")
                }
            } catch (e: Exception) {
                log(
                    LogLevel.WARNING,
                    "Capability check failed (non-critical): ${e::class.simpleName}: ${e.message}"
                )
            }

            log(LogLevel.INFO, "--- Check complete ---")
        }
    }

    fun sendConfig(context: android.content.Context) {
        if (url.isBlank()) {
            log(LogLevel.ERROR, "URL is empty — aborting")
            return
        }
        if (apiKey.isBlank()) {
            log(LogLevel.ERROR, "API key is empty — aborting")
            return
        }

        viewModelScope.launch {
            isSending = true
            log(LogLevel.INFO, "--- Sending config ---")
            log(LogLevel.INFO, "URL: $url")
            log(
                LogLevel.INFO,
                "API key: ${apiKey.take(4)}${"*".repeat((apiKey.length - 4).coerceAtLeast(0))}"
            )

            // Pre-flight: log connected nodes
            try {
                val nodes = Wearable.getNodeClient(context).connectedNodes.await()
                if (nodes.isEmpty()) {
                    log(
                        LogLevel.WARNING,
                        "No connected nodes at send time — data may queue until watch connects"
                    )
                } else {
                    nodes.forEach {
                        log(
                            LogLevel.INFO, "Target node: '${it.displayName}' (${it.id})"
                        )
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.WARNING, "Could not list nodes before send: ${e.message}")
            }

            val sender = ConfigSender(context)
            val result = sender.sendConfig(url, apiKey)

            result.fold(onSuccess = {
                log(
                    LogLevel.SUCCESS,
                    "putDataItem succeeded — data sent to /config/initialSetup"
                )
                log(
                    LogLevel.INFO,
                    "Note: success means the Data Layer accepted the item; delivery to watch depends on connectivity"
                )
            }, onFailure = { e ->
                log(LogLevel.ERROR, "sendConfig failed: ${e::class.simpleName}")
                log(LogLevel.ERROR, "Message: ${e.message ?: "(null)"}")
                e.cause?.let {
                    log(
                        LogLevel.ERROR, "Cause: ${it::class.simpleName}: ${it.message}"
                    )
                }
            })

            isSending = false
            log(LogLevel.INFO, "--- Done ---")
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CompanionAppTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    ConfigScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
fun ConfigScreen(modifier: Modifier = Modifier, vm: MainViewModel = viewModel()) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Watch Config Sender", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = vm.url,
            onValueChange = { vm.url = it },
            label = { Text("Server URL") },
            placeholder = { Text("http://192.168.x.x:8080") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = vm.apiKey,
            onValueChange = { vm.apiKey = it },
            label = { Text("API Key") },
            placeholder = { Text("your-api-key") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { vm.checkWearableStatus(context) }, modifier = Modifier.weight(1f)
            ) {
                Text("Check Status")
            }

            Button(
                onClick = { vm.sendConfig(context) },
                enabled = !vm.isSending,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (vm.isSending) "Sending..." else "Send to Watch")
            }
        }

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Debug Log", style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { vm.clearLogs() }) {
                Text("Clear")
            }
        }

        if (vm.logs.isEmpty()) {
            Text(
                "No logs yet. Press 'Check Status' to test Wearable connectivity.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                vm.logs.forEach { entry ->
                    LogLine(entry)
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
fun LogLine(entry: MainViewModel.LogEntry) {
    val (bg, fg) = when (entry.level) {
        MainViewModel.LogLevel.ERROR -> Color(0xFFFFEBEE) to Color(0xFFB71C1C)
        MainViewModel.LogLevel.WARNING -> Color(0xFFFFF8E1) to Color(0xFFE65100)
        MainViewModel.LogLevel.SUCCESS -> Color(0xFFE8F5E9) to Color(0xFF1B5E20)
        MainViewModel.LogLevel.INFO -> Color.Transparent to Color.Unspecified
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = entry.time,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "[${entry.level.name[0]}]",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = fg
        )
        Text(
            text = entry.message,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = if (fg == Color.Unspecified) MaterialTheme.colorScheme.onSurface else fg,
            modifier = Modifier.weight(1f)
        )
    }
}
