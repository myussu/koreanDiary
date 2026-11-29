package com.jorge.koreandiary.desktop.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ink.HandwritingRecognizer
import com.jorge.koreandiary.kiwi.KiwiService
import com.jorge.koreandiary.settings.*
import kotlinx.coroutines.launch

@Composable
internal fun DiarySettings(c: AppContainer, onBack: () -> Unit) {
    val saved by c.settings.state.collectAsState()
    var draft by remember(c) { mutableStateOf(saved) }
    LaunchedEffect(saved.level, saved.grammarLevels) { draft = draft.copy(level = saved.level, grammarLevels = saved.grammarLevels) }
    var authorizing by remember { mutableStateOf(false) }
    val keys = remember(c) { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val link by c.driveSync.state.collectAsState()
    fun chooseDriveClient(): Boolean {
        val chooser = javax.swing.JFileChooser().apply {
            dialogTitle = "Elige el cliente OAuth de escritorio de Google"
            fileFilter = javax.swing.filechooser.FileNameExtensionFilter("Cliente de Google (.json)", "json")
        }
        if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) return false
        c.driveAuth.configure(chooser.selectedFile)
        return true
    }
    var message by remember { mutableStateOf("") }
    var voicePack by remember { mutableStateOf("Comprobando el reconocedor…") }
    LaunchedEffect(c) {
        voicePack = runCatching { if (c.recognizer.isModelDownloaded()) "Escritura a mano coreana disponible." else HandwritingRecognizer.INSTALL }
            .getOrElse { it.message ?: "No se pudo comprobar la escritura a mano." }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppTextButton(onClick = onBack) { Text("‹ Volver") }
            Text("Ajustes del diario", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            AppButton(onClick = {
                message = runCatching {
                    keys.filterValues { it.isNotBlank() }.forEach { (id, value) -> c.secrets.put(id, value) }
                    c.settings.update { draft }
                    c.explainOverride.value = null
                    keys.clear()
                    "Ajustes guardados."
                }.getOrElse { "No se pudieron guardar los ajustes: " + it.message }
            }) { Text("Guardar ajustes") }
        }
        if (message.isNotBlank()) Text(message, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.secondary)
        Column(Modifier.weight(1f).widthIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            com.jorge.koreandiary.ui.StudySyncPanel(c.driveSync, authorizing, onConnect = {
                scope.launch {
                    authorizing = true
                    try {
                        if (!c.driveAuth.configured && !chooseDriveClient()) return@launch
                        c.driveSync.connect(c.driveAuth.authorize())
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { c.driveSync.report(e.message ?: "No se pudo conectar con Google.") }
                    finally { authorizing = false }
                }
            }, onDisconnect = { scope.launch { c.driveSync.disconnect() } })
            if (!link.connected && c.driveAuth.configured) AppTextButton(onClick = {
                runCatching { chooseDriveClient() }.onFailure { c.driveSync.report(it.message.orEmpty()) }
            }, enabled = !authorizing) { Text("Cambiar cliente de Google…") }
            HorizontalDivider()
            Text("Estudio y escritura", style = MaterialTheme.typography.titleMedium)
            Field("Nivel actual", draft.level) { draft = draft.copy(level = it) }
            Field("Niveles de gramática a sugerir (separados por coma)", draft.grammarLevels) { draft = draft.copy(grammarLevels = it) }
            Field("Mi perfil para las correcciones", draft.profile) { draft = draft.copy(profile = it) }
            Text(voicePack)
            Choices("Grosor del lápiz", listOf("fino" to "Fino", "medio" to "Medio", "grueso" to "Grueso"), draft.penWidth) { draft = draft.copy(penWidth = it) }
            Check("Usar la presión del lápiz", draft.penPressure) { draft = draft.copy(penPressure = it) }
            Check("Mostrar la mascota", draft.showMascot) { draft = draft.copy(showMascot = it) }
            val install by c.kiwi.install.collectAsState()
            Text("Analizador de oraciones (Kiwi)", style = MaterialTheme.typography.titleMedium)
            when (val state = install) {
                is KiwiService.Install.Downloading -> Text("Descargando: " + state.done / 1048576 + " de " + state.total / 1048576 + " MB")
                KiwiService.Install.Unpacking -> Text("Preparando el modelo…")
                is KiwiService.Install.Ready -> AppOutlinedButton(onClick = c.kiwi::remove) { Text("Quitar el modelo instalado") }
                is KiwiService.Install.Failed -> {
                    Text(state.message)
                    AppOutlinedButton(onClick = { if (c.kiwi.isInstalled()) c.kiwi.retry() else c.kiwi.download() }) { Text("Reintentar") }
                }
                KiwiService.Install.Missing -> AppOutlinedButton(onClick = c.kiwi::download) { Text("Descargar Kiwi (84 MB)") }
            }
            HorizontalDivider()
            Text("Corrección y explicaciones", style = MaterialTheme.typography.titleMedium)
            val apis = listOf(ProviderId.GEMINI to "Gemini", ProviderId.AZURE to "Azure OpenAI")
            Choices("Revisar con", listOf(ProviderId.SHARE to "Compartir con un chat") + apis, draft.defaultProvider) { draft = draft.copy(defaultProvider = it) }
            Choices("Explicar con", apis, draft.explainProvider) { draft = draft.copy(explainProvider = it) }
            Check("Usar respuestas fijas de prueba (Gemini y Azure, sin conexión)", draft.fixedAi) { draft = draft.copy(fixedAi = it) }
            Field("Modelo de Gemini", draft.geminiModel) { draft = draft.copy(geminiModel = it) }
            Field("Modelo de Gemini para explicaciones", draft.explainModel) { draft = draft.copy(explainModel = it) }
            Field("Endpoint de Azure", draft.azureEndpoint) { draft = draft.copy(azureEndpoint = it) }
            Field("Despliegue de Azure", draft.azureDeployment) { draft = draft.copy(azureDeployment = it) }
            Field("Límite diario de Gemini", draft.geminiDailyLimit.toString()) { it.toIntOrNull()?.let { n -> draft = draft.copy(geminiDailyLimit = n.coerceAtLeast(0)) } }
            Field("Límite diario de Azure", draft.azureDailyLimit.toString()) { it.toIntOrNull()?.let { n -> draft = draft.copy(azureDailyLimit = n.coerceAtLeast(0)) } }
            HorizontalDivider()
            Text("Escenas", style = MaterialTheme.typography.titleMedium)
            Check("Escena viva", draft.liveScene) { draft = draft.copy(liveScene = it) }
            Check("Dibujar con Claude al revisar una escena", draft.sceneDrawAuto) { draft = draft.copy(sceneDrawAuto = it) }
            Field("Modelo de Claude para dibujos", draft.claudeModel) { draft = draft.copy(claudeModel = it) }
            Text("Claves de esta PC", style = MaterialTheme.typography.titleMedium)
            listOf(SecretStore.GEMINI_KEY to "Gemini", SecretStore.AZURE_KEY to "Azure", SecretStore.CLAUDE_KEY to "Claude").forEach { (id, name) ->
                val stored = c.secrets.has(id)
                OutlinedTextField(keys[id].orEmpty(), { keys[id] = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (stored) "Reemplazar clave de $name" else "Clave de $name") }, visualTransformation = PasswordVisualTransformation())
                if (stored) AppTextButton(onClick = { c.secrets.put(id, null); keys.remove(id); message = "Se quitó la clave de $name." }) { Text("Quitar clave de $name") }
            }
            AppOutlinedButton(onClick = { scope.launch { message = runCatching { c.sceneDrawings.test() }.getOrElse { it.message.orEmpty() } } }) { Text("Probar conexión con Claude") }
        }
    }
}

@Composable private fun Field(label: String, value: String, set: (String) -> Unit) {
    OutlinedTextField(value, set, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
}
@Composable private fun Check(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(value, set); Text(label) }
}
@Composable private fun Choices(label: String, options: List<Pair<String, String>>, selected: String, set: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (id, name) -> FilterChip(selected == id, onClick = { set(id) }, label = { Text(name) }) }
    }
}
