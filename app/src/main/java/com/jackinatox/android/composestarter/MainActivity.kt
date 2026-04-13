package com.jackinatox.android.composestarter

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.jackinatox.android.composestarter.data.ConfigSender
import com.jackinatox.android.composestarter.ui.theme.CompanionAppTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "CompanionApp"

// Heuristic: Wear OS nodes tend to appear in getConnectedNodes().
// We additionally cross-reference with the capability client to flag likely watches.
private const val WEAR_CAPABILITY = "wear"

data class WearNode(
    val node: Node,
    val likelyWatch: Boolean
)

class MainViewModel : ViewModel() {
    var url by mutableStateOf("http://")
    var apiKey by mutableStateOf("")
    var isSending by mutableStateOf(false)
    var isRefreshing by mutableStateOf(false)

    var nodes by mutableStateOf<List<WearNode>>(emptyList())
    var selectedNodeId by mutableStateOf<String?>(null)

    val logs = mutableStateListOf<LogEntry>()

    data class LogEntry(val time: String, val level: LogLevel, val message: String)
    enum class LogLevel { INFO, SUCCESS, WARNING, ERROR }

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    private fun log(level: LogLevel, message: String) {
        val entry = LogEntry(timeFormat.format(Date()), level, message)
        logs.add(0, entry)
        when (level) {
            LogLevel.ERROR -> Log.e(TAG, message)
            LogLevel.WARNING -> Log.w(TAG, message)
            else -> Log.i(TAG, message)
        }
    }

    fun clearLogs() = logs.clear()

    fun refreshNodes(context: android.content.Context) {
        viewModelScope.launch {
            isRefreshing = true
            log(LogLevel.INFO, "--- Scanning for nodes ---")

            // Collect node IDs that advertise the "wear" capability
            val wearNodeIds = try {
                Wearable.getCapabilityClient(context)
                    .getCapability(WEAR_CAPABILITY, com.google.android.gms.wearable.CapabilityClient.FILTER_REACHABLE)
                    .await()
                    .nodes
                    .map { it.id }
                    .toSet()
            } catch (e: Exception) {
                log(LogLevel.WARNING, "Capability check failed (will still show all nodes): ${e.message}")
                emptySet()
            }

            val allNodes = try {
                Wearable.getNodeClient(context).connectedNodes.await()
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to get connected nodes: ${e::class.simpleName}: ${e.message}")
                isRefreshing = false
                return@launch
            }

            nodes = allNodes.map { node ->
                WearNode(node = node, likelyWatch = node.id in wearNodeIds || wearNodeIds.isEmpty())
            }

            if (nodes.isEmpty()) {
                log(LogLevel.WARNING, "No connected nodes found — is the watch paired and nearby?")
            } else {
                log(LogLevel.SUCCESS, "Found ${nodes.size} node(s):")
                nodes.forEach { wn ->
                    val watchTag = if (wn.likelyWatch) " [watch]" else ""
                    log(LogLevel.INFO, "  '${wn.node.displayName}'$watchTag  id=${wn.node.id}  nearby=${wn.node.isNearby}")
                }
            }

            // Auto-select the first likely watch if nothing is selected yet
            if (selectedNodeId == null) {
                val auto = nodes.firstOrNull { it.likelyWatch } ?: nodes.firstOrNull()
                auto?.let {
                    selectedNodeId = it.node.id
                    log(LogLevel.INFO, "Auto-selected: '${it.node.displayName}'")
                }
            }

            isRefreshing = false
            log(LogLevel.INFO, "--- Scan complete ---")
        }
    }

    fun sendConfig(context: android.content.Context) {
        val nodeId = selectedNodeId
        if (nodeId == null) {
            log(LogLevel.ERROR, "No node selected — scan and select a device first")
            return
        }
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
            val targetName = nodes.find { it.node.id == nodeId }?.node?.displayName ?: nodeId
            log(LogLevel.INFO, "--- Sending config ---")
            log(LogLevel.INFO, "Target: '$targetName' ($nodeId)")
            log(LogLevel.INFO, "URL: $url")
            log(LogLevel.INFO, "API key: ${apiKey.take(4)}${"*".repeat((apiKey.length - 4).coerceAtLeast(0))}")

            val result = ConfigSender(context).sendConfig(nodeId, url, apiKey)

            result.fold(
                onSuccess = {
                    log(LogLevel.SUCCESS, "Message sent to '$targetName' on path /config/initialSetup")
                    log(LogLevel.INFO, "Watch app must handle this via a WearableListenerService")
                },
                onFailure = { e ->
                    log(LogLevel.ERROR, "sendMessage failed: ${e::class.simpleName}")
                    log(LogLevel.ERROR, "Message: ${e.message ?: "(null)"}")
                    e.cause?.let { log(LogLevel.ERROR, "Cause: ${it::class.simpleName}: ${it.message}") }
                }
            )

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Watch Config Sender", style = MaterialTheme.typography.headlineSmall)

        // ── Device picker ────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Target Device", style = MaterialTheme.typography.labelLarge)
            TextButton(
                onClick = { vm.refreshNodes(context) },
                enabled = !vm.isRefreshing
            ) {
                Text(if (vm.isRefreshing) "Scanning..." else "Scan")
            }
        }

        if (vm.nodes.isEmpty()) {
            Text(
                "No devices found. Press Scan to search for connected Wear OS nodes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    .padding(12.dp)
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                vm.nodes.forEach { wn ->
                    NodeRow(
                        wearNode = wn,
                        selected = vm.selectedNodeId == wn.node.id,
                        onClick = { vm.selectedNodeId = wn.node.id }
                    )
                }
            }
        }

        HorizontalDivider()

        // ── Config fields ────────────────────────────────────────────────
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

        Button(
            onClick = { vm.sendConfig(context) },
            enabled = !vm.isSending && vm.selectedNodeId != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (vm.isSending) "Sending..." else "Send to Watch")
        }

        HorizontalDivider()

        // ── Debug log ────────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Debug Log", style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { vm.clearLogs() }) { Text("Clear") }
        }

        if (vm.logs.isEmpty()) {
            Text(
                "No logs yet. Press Scan to start.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                vm.logs.forEach { entry -> LogLine(entry) }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
fun NodeRow(wearNode: WearNode, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(wearNode.node.displayName, style = MaterialTheme.typography.bodyMedium)
                if (wearNode.likelyWatch) {
                    Text(
                        "watch",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.primaryContainer,
                                RoundedCornerShape(4.dp)
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                if (!wearNode.node.isNearby) {
                    Text(
                        "not nearby",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.errorContainer,
                                RoundedCornerShape(4.dp)
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                wearNode.node.id,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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
        Text(entry.time, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("[${entry.level.name[0]}]", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = fg)
        Text(
            entry.message,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = if (fg == Color.Unspecified) MaterialTheme.colorScheme.onSurface else fg,
            modifier = Modifier.weight(1f)
        )
    }
}
