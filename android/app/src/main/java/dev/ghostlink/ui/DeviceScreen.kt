package dev.ghostlink.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.R
import dev.ghostlink.phone.Capability

@Composable
fun DeviceScreen(vm: MainViewModel) {
    LaunchedEffect(Unit) {
        if (vm.capabilities.isEmpty()) vm.refreshCapabilities()
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.gl_logo),
                contentDescription = "GhostLink",
                modifier = Modifier.size(56.dp),
                contentScale = ContentScale.Fit,
            )
            Spacer(Modifier.size(12.dp))
            Column {
                Text("GhostLink", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Multiferramenta de bolso",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val context = LocalContext.current
        val export = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(vm.buildReport().toByteArray()) }
                }.onSuccess { vm.notify("Relatório exportado") }
                    .onFailure { vm.notify("Falha ao exportar: ${it.message}") }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            val present = vm.capabilities.count { it.present }
            Label("HARDWARE · $present de ${vm.capabilities.size}")
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = {
                export.launch("ghostlink-${System.currentTimeMillis() / 1000}.txt")
            }) { Text("Exportar") }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(vm.capabilities, key = { it.id }) { cap -> CapabilityRow(cap) }
        }
    }
}

@Composable
private fun CapabilityRow(cap: Capability) {
    val dot = if (cap.present) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.fillMaxWidth()) {
                Text(
                    cap.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (cap.present) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(cap.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
