package com.jorge.koreandiary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.sync.StudySync
import java.text.DateFormat
import java.util.Date

@Composable
fun StudySyncPanel(sync: StudySync, authorizing: Boolean, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val status by sync.state.collectAsState()
    val pending by sync.pending.collectAsState(0)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Sincronización con Google Drive", style = MaterialTheme.typography.titleMedium)
        Text("Comparte vocabulario, gramática, niveles, repasos y sugerencias de Diario y Escenas entre tus equipos. La escritura y las imágenes se guardan en cada equipo.")
        if (status.connected) {
            Text(status.email.ifBlank { "Cuenta de Google conectada" })
            Text(if (status.busy) "Sincronizando…" else if (status.lastSync == 0L) "Esperando la primera sincronización."
                else "Última sincronización · " + DateFormat.getDateTimeInstance().format(Date(status.lastSync)))
            if (pending > 0) Text("Cambios pendientes de enviar · $pending")
        }
        if (status.message.isNotBlank()) Text(status.message, color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!status.connected || status.message.isNotBlank()) AppButton(onClick = onConnect, enabled = !authorizing && !status.busy) {
                Text(if (authorizing) "Esperando a Google…" else "Conectar con Google")
            }
            if (status.connected) {
                AppOutlinedButton(onClick = sync::request, enabled = !status.busy) { Text("Sincronizar ahora") }
                AppTextButton(onClick = onDisconnect, enabled = !status.busy) { Text("Desconectar este equipo") }
            }
        }
    }
}
