package dev.ghostlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.phone.Permissions

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Mono(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(key, Modifier.width(120.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = FontFamily.Monospace)
    }
}

/** Barra de sinal simples a partir do RSSI. */
@Composable
fun SignalText(rssi: Int) {
    val bars = when {
        rssi >= -55 -> "▂▄▆█"
        rssi >= -67 -> "▂▄▆░"
        rssi >= -78 -> "▂▄░░"
        else -> "▂░░░"
    }
    Text("$bars $rssi", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun BusyIndicator() {
    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
}

/**
 * Devolve uma ação que garante as [perms] antes de rodar [onGranted].
 * Se já concedidas, roda direto; senão pede e roda no retorno. [onDenied] em caso de negativa.
 */
@Composable
fun rememberPermissionAction(
    perms: Array<String>,
    onDenied: () -> Unit = {},
    onGranted: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) onGranted() else onDenied()
    }
    return {
        if (Permissions.granted(context, perms)) onGranted() else launcher.launch(perms)
    }
}

/** Mostra o conteúdo só com o módulo conectado; senão, um convite para conectar. */
@Composable
fun RequireModule(status: ConnStatus, onConnect: () -> Unit, content: @Composable () -> Unit) {
    if (status == ConnStatus.Connected) {
        content()
        return
    }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Usb, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(12.dp))
        Text(
            "Esta função usa o módulo (ESP32 ou ESP8266). Ligue-o no cabo OTG e conecte.",
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.size(16.dp))
        Button(onClick = onConnect, enabled = status == ConnStatus.Disconnected) {
            Text(if (status == ConnStatus.Connecting) "Conectando…" else "Conectar")
        }
    }
}
