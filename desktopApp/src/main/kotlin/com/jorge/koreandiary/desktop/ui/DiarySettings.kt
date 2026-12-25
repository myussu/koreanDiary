package com.jorge.koreandiary.desktop.ui

import com.jorge.koreandiary.desktop.DesktopUpdate
import com.jorge.koreandiary.desktop.DesktopUpdater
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
import com.jorge.koreandiary.scene.SceneDrawings
import com.jorge.koreandiary.ai.ClaudeClient
import com.jorge.koreandiary.settings.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DiarySettings(
    c: AppContainer,
    onBack: () -> Unit,
    onOpenDrawings: () -> Unit = {},
    pickDriveClient: suspend () -> File? = ::chooseDriveClientFile,
) {
    val saved by c.settings.state.collectAsState()
    var draft by remember(c) { mutableStateOf(saved) }
    LaunchedEffect(saved.level, saved.grammarLevels) { draft = draft.copy(level = saved.level, grammarLevels = saved.grammarLevels) }
    var authorizing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var keysVersion by remember { mutableIntStateOf(0) }
    val keys = remember(c) { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val link by c.driveSync.state.collectAsState()
    suspend fun chooseDriveClient(): Boolean {
        val file = pickDriveClient() ?: return false
        withContext(Dispatchers.IO) { c.driveAuth.configure(file) }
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
            AppButton(enabled = !saving, onClick = {
                if (saving) return@AppButton
                saving = true
                val pendingKeys = keys.filterValues { it.isNotBlank() }.toMap()
                // Normalizamos modelos/endpoints para no guardar valores vacíos o con espacios (HTTP 404).
                val defaults = AppSettings()
                val normalized = draft.copy(
                    geminiModel = draft.geminiModel.trim().ifEmpty { defaults.geminiModel },
                    explainModel = draft.explainModel.trim().ifEmpty { defaults.explainModel },
                    claudeModel = draft.claudeModel.trim().ifEmpty { ClaudeClient.DEFAULT_MODEL },
                    claudeTextModel = draft.claudeTextModel.trim().ifEmpty { ClaudeClient.DEFAULT_TEXT_MODEL },
                    azureEndpoint = draft.azureEndpoint.trim(),
                    azureDeployment = draft.azureDeployment.trim(),
                )
                draft = normalized
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            pendingKeys.forEach { (id, value) -> c.secrets.put(id, value) }
                            // Lo que esta pantalla no edita se conserva como está ahora: la prueba de vocabulario
                            // (pudo llegar por Drive con Ajustes abierto) y el renglón de la hoja.
                            c.settings.update { now ->
                                normalized.copy(
                                    vocabTest = now.vocabTest,
                                    lineRatio = now.lineRatio,
                                    pageZoom = now.pageZoom,
                                    ankiWordDeck = now.ankiWordDeck,
                                    ankiSentenceDeck = now.ankiSentenceDeck,
                                    ankiConvWordDeck = now.ankiConvWordDeck,
                                    ankiConvSentenceDeck = now.ankiConvSentenceDeck,
                                )
                            }
                        }
                        // Solo se borran las claves que realmente se guardaron; si falló DPAPI o disco, no se pierden.
                        pendingKeys.forEach { (id, value) -> if (keys[id] == value) keys.remove(id) }
                        keysVersion++
                        message = "Ajustes guardados."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        message = "No se pudieron guardar los ajustes: " + e.message
                    } finally {
                        saving = false
                    }
                }
            }) { Text(if (saving) "Guardando…" else "Guardar ajustes") }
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
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { c.driveSync.report(e.message ?: "No se pudo conectar con Google.") }
                    finally { authorizing = false }
                }
            }, onDisconnect = {
                // Corre en appScope para que volver de Ajustes no corte la desconexión a medias.
                c.appScope.launch { runCatching { c.driveSync.disconnect() } }
            })
            if (!link.connected && c.driveAuth.configured) AppTextButton(onClick = {
                scope.launch {
                    authorizing = true
                    try {
                        if (chooseDriveClient()) {
                            c.driveSync.report("")
                            message = "Cliente de Google actualizado."
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        c.driveSync.report(e.message.orEmpty())
                    } finally {
                        authorizing = false
                    }
                }
            }, enabled = !authorizing) { Text("Cambiar cliente de Google…") }
            // Los mismos grupos que en el celular, para que «Ajustes › IA» o «Ajustes › Escritura» de los
            // avisos lleven al mismo lugar en las dos versiones. Aquí van todos en una sola página.
            HorizontalDivider()
            Text("General", style = MaterialTheme.typography.titleMedium)
            Field("Nivel actual", draft.level) { draft = draft.copy(level = it) }
            Field("Niveles de gramática a sugerir (separados por coma)", draft.grammarLevels) { draft = draft.copy(grammarLevels = it) }
            Field("Mi perfil para las correcciones", draft.profile) { draft = draft.copy(profile = it) }
            Check("Mostrar la mascota", draft.showMascot) { draft = draft.copy(showMascot = it) }
            HorizontalDivider()
            Text("Escritura", style = MaterialTheme.typography.titleMedium)
            Text(voicePack)
            Choices("Grosor del lápiz", listOf("fino" to "Fino", "medio" to "Medio", "grueso" to "Grueso"), draft.penWidth) { draft = draft.copy(penWidth = it) }
            Check("Usar la presión del lápiz", draft.penPressure) { draft = draft.copy(penPressure = it) }
            Check("Leer tu letra con IA al pulsar «Revisar» (imagen)", draft.aiHandwritingRead) { draft = draft.copy(aiHandwritingRead = it) }
            Text(
                "Envía la hoja como imagen a tu IA (Gemini, Azure o Claude) para transcribirla literalmente sin corregir tus faltas. Si falla o no hay red, vuelve a Windows Ink. «Verificar», «Actualizar» y la escena viva siguen locales y sin cuota.",
                style = MaterialTheme.typography.bodySmall,
            )
            val install by c.kiwi.install.collectAsState()
            // Mismos nombres que en el celular (Ajustes › Escritura): la lista de funciones vale para los dos.
            Text("Analizador de oraciones", style = MaterialTheme.typography.labelLarge)
            when (val state = install) {
                is KiwiService.Install.Downloading -> Text("Descargando: " + state.done / 1048576 + " de " + state.total / 1048576 + " MB")
                KiwiService.Install.Unpacking -> Text("Preparando el analizador…")
                is KiwiService.Install.Ready -> {
                    Text("Listo: Kiwi " + KiwiService.VERSION + " en esta PC. Tocar una palabra, el repaso rápido, la escena viva, «Revisar» y «Desglosar» miran la oración entera.")
                    AppOutlinedButton(onClick = c.kiwi::remove) { Text("Quitar") }
                }
                is KiwiService.Install.Failed -> {
                    Text(state.message)
                    AppOutlinedButton(onClick = { if (c.kiwi.isInstalled()) c.kiwi.retry() else c.kiwi.download() }) { Text("Reintentar") }
                }
                KiwiService.Install.Missing -> AppOutlinedButton(onClick = c.kiwi::download) { Text("Descargar analizador (84 MB)") }
            }
            HorizontalDivider()
            Text("Actualizaciones", style = MaterialTheme.typography.titleMedium)
            val update by DesktopUpdater.state.collectAsState()
            Text(
                "Esta versión: ${DesktopUpdater.currentName}. " + when (val u = update) {
                    DesktopUpdate.Idle -> "La app busca una versión nueva al abrirse y cada 6 horas."
                    DesktopUpdate.Checking -> "Buscando…"
                    DesktopUpdate.UpToDate -> "Es la última."
                    DesktopUpdate.NotInstalled -> "Hay una versión nueva, pero esta app no corre desde la carpeta del ZIP: bájala de GitHub."
                    is DesktopUpdate.Available -> "Hay una versión nueva: ${u.release.versionName}."
                    is DesktopUpdate.Downloading -> "Bajando la ${u.release.versionName}… ${u.percent} %"
                    is DesktopUpdate.Ready -> "La ${u.release.versionName} está lista: la app se cierra guardando y se vuelve a abrir sola."
                    is DesktopUpdate.Failed -> u.message
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val working = update is DesktopUpdate.Checking || update is DesktopUpdate.Downloading || update is DesktopUpdate.Ready
                AppOutlinedButton(onClick = { DesktopUpdater.check() }, enabled = !working) { Text("Buscar actualización") }
                if (update is DesktopUpdate.Available || (update as? DesktopUpdate.Failed)?.release != null) {
                    AppButton(onClick = DesktopUpdater::download) { Text("Actualizar y reiniciar") }
                }
            }
            HorizontalDivider()
            Text("IA", style = MaterialTheme.typography.titleMedium)
            val apis = listOf(ProviderId.GEMINI to "Gemini", ProviderId.AZURE to "Azure OpenAI")
            Choices("Revisar con", listOf(ProviderId.SHARE to "Compartir con un chat") + apis + (ProviderId.CLAUDE to "Claude"), draft.defaultProvider) { draft = draft.copy(defaultProvider = it) }
            Check("Usar respuestas fijas de prueba (Gemini, Azure y Claude, sin conexión)", draft.fixedAi) { draft = draft.copy(fixedAi = it) }
            Field("Modelo de Gemini", draft.geminiModel) { draft = draft.copy(geminiModel = it) }
            Choices("Cuánto piensa Gemini al corregir, explicar y leer tu letra", GeminiChoice.LEVELS, draft.geminiThinking) { draft = draft.copy(geminiThinking = it) }
            Choices("Cuánto piensa Gemini en «¿Cómo digo?» y «Actualizar»", GeminiChoice.LEVELS, draft.geminiQuickThinking) { draft = draft.copy(geminiQuickThinking = it) }
            Text("Mucho recomienda mejor; Poco contesta en segundos y gasta menos.", style = MaterialTheme.typography.bodySmall)
            Field("Endpoint de Azure", draft.azureEndpoint) { draft = draft.copy(azureEndpoint = it) }
            Field("Despliegue de Azure", draft.azureDeployment) { draft = draft.copy(azureDeployment = it) }
            Field("Límite diario de Gemini", draft.geminiDailyLimit.toString()) { it.toIntOrNull()?.let { n -> draft = draft.copy(geminiDailyLimit = n.coerceAtLeast(0)) } }
            Field("Límite diario de Azure", draft.azureDailyLimit.toString()) { it.toIntOrNull()?.let { n -> draft = draft.copy(azureDailyLimit = n.coerceAtLeast(0)) } }
            // Claude revisa con la clave de los dibujos (Escenas, más abajo).
            Field("Modelo de Claude para revisar y explicar", draft.claudeTextModel) { draft = draft.copy(claudeTextModel = it) }
            Choices("Cuánto piensa Claude", listOf("low" to "Poco", "medium" to "Medio", "high" to "Mucho"), draft.claudeEffort) { draft = draft.copy(claudeEffort = it) }
            Field("Límite diario de Claude", draft.claudeDailyLimit.toString()) { it.toIntOrNull()?.let { n -> draft = draft.copy(claudeDailyLimit = n.coerceAtLeast(0)) } }
            KeyFields(c, keys, keysVersion, listOf(SecretStore.GEMINI_KEY to "Gemini", SecretStore.AZURE_KEY to "Azure"), scope, { keysVersion++ }) { message = it }
            // Quién explica lo que el diccionario no tiene y traduce el repaso rápido.
            Text("Explicaciones", style = MaterialTheme.typography.labelLarge)
            Text(
                "Quién explica palabras y gramática: tocar una palabra, «Más sobre esto», las tarjetas de sugerencias y las traducciones del repaso rápido. Conviene un modelo más fuerte que el de corregir: un desglose inventado desvía el estudio.",
                style = MaterialTheme.typography.bodySmall,
            )
            Choices("Explicar con", apis + (ProviderId.CLAUDE to "Claude"), draft.explainProvider) { draft = draft.copy(explainProvider = it) }
            Field("Modelo de Gemini para explicaciones", draft.explainModel) { draft = draft.copy(explainModel = it) }
            // Si pulsaste «Probar con …» porque el elegido falló, se dice y se puede volver (como en el celular).
            val override by c.explainOverride.collectAsState()
            override?.let { o ->
                Text(
                    "Por ahora explica ${o.label}: lo elegiste con «Probar con …» porque el modelo de aquí falló. Dura hasta cerrar la app.",
                    style = MaterialTheme.typography.bodySmall,
                )
                AppTextButton(onClick = { c.explainOverride.value = null }) { Text("Volver al elegido") }
            }
            Text(explainingNow(c, saved), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Escenas", style = MaterialTheme.typography.titleMedium)
            Check("Escena viva", draft.liveScene) { draft = draft.copy(liveScene = it) }
            // Mismos nombres que en el celular (Ajustes › Escenas → «Dibujos nuevos (Claude)»).
            Text("Dibujos nuevos (Claude)", style = MaterialTheme.typography.labelLarge)
            Text(
                "Al revisar una escena, lo que se ve y la escena viva no sabía pintar lo dibuja Claude en acuarela, con tu clave de la API de Claude (se paga por uso) y como mucho ${SceneDrawings.DAILY_LIMIT} dibujos por día.",
                style = MaterialTheme.typography.bodySmall,
            )
            KeyFields(c, keys, keysVersion, listOf(SecretStore.CLAUDE_KEY to "Claude"), scope, { keysVersion++ }) { message = it }
            Field("Modelo de Claude para dibujos", draft.claudeModel) { draft = draft.copy(claudeModel = it) }
            var claudeTest by remember { mutableStateOf<String?>(null) }
            AppOutlinedButton(onClick = {
                // Como en el celular, se prueba lo que acabas de escribir: primero se guarda en IO y solo
                // tras éxito se limpia el campo, para no perder la clave si falla DPAPI o el disco.
                val pendingKey = keys[SecretStore.CLAUDE_KEY]?.takeIf { it.isNotBlank() }
                val modelToSave = draft.claudeModel.trim().ifEmpty { ClaudeClient.DEFAULT_MODEL }
                draft = draft.copy(claudeModel = modelToSave)
                claudeTest = "Probando…"
                scope.launch {
                    claudeTest = try {
                        withContext(Dispatchers.IO) {
                            if (pendingKey != null) c.secrets.put(SecretStore.CLAUDE_KEY, pendingKey)
                            c.settings.update { it.copy(claudeModel = modelToSave) }
                        }
                        if (pendingKey != null && keys[SecretStore.CLAUDE_KEY] == pendingKey) {
                            keys.remove(SecretStore.CLAUDE_KEY)
                            keysVersion++
                        }
                        c.sceneDrawings.test()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e.message ?: e.javaClass.simpleName
                    }
                }
            }, enabled = claudeTest != "Probando…") { Text("Probar conexión") }
            claudeTest?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Check("Dibujar al revisar una escena", draft.sceneDrawAuto) { draft = draft.copy(sceneDrawAuto = it) }
            Text(
                "Apagado, lo nuevo queda en espera en la ventana de dibujos y lo dibujas con «Dibujar». Hoy: ${c.sceneDrawings.usedToday()} de ${SceneDrawings.DAILY_LIMIT}.",
                style = MaterialTheme.typography.bodySmall,
            )
            AppOutlinedButton(onClick = onOpenDrawings) { Text("Ver dibujos") }
        }
    }
}

/** «Ahora explica …»: con qué se explica según lo guardado (igual que en Ajustes › IA › Explicaciones del celular). */
private fun explainingNow(c: AppContainer, s: AppSettings): String {
    val azureReady = c.isConfigured(ProviderId.AZURE)
    val geminiReady = c.isConfigured(ProviderId.GEMINI)
    val claudeReady = c.isConfigured(ProviderId.CLAUDE)
    val claudeName = s.claudeTextModel.trim().ifEmpty { ClaudeClient.DEFAULT_TEXT_MODEL }
    return when {
        s.explainProvider == ProviderId.AZURE && azureReady -> "Ahora explica Azure (despliegue «${s.azureDeployment}»). Cada consulta cuenta en su límite diario."
        s.explainProvider == ProviderId.CLAUDE && claudeReady -> "Ahora explica Claude ($claudeName). Se paga por uso y cuenta en su límite diario."
        geminiReady -> "Ahora explica Gemini con ${s.explainModel.trim().ifEmpty { AppSettings().explainModel }}" +
            (if (s.explainProvider == ProviderId.AZURE) " porque Azure no está configurado." else if (s.explainProvider == ProviderId.CLAUDE) " porque Claude no está configurado." else ".") +
            " Su capa gratis da menos consultas al día que el modelo de corregir."
        azureReady -> "Ahora explica Azure (despliegue «${s.azureDeployment}»): Gemini no está configurado."
        claudeReady -> "Ahora explica Claude ($claudeName): Gemini no está configurado."
        else -> "Configura Gemini, Claude o Azure (sus claves están arriba; la de Claude, en Escenas) y pulsa «Guardar ajustes»."
    }
}

/** Las claves de esta PC (cifradas con DPAPI; no viajan en la copia ni por Drive). Se guardan con «Guardar ajustes». */
@Composable private fun KeyFields(
    c: AppContainer,
    keys: MutableMap<String, String>,
    keysVersion: Int,
    names: List<Pair<String, String>>,
    scope: kotlinx.coroutines.CoroutineScope,
    onChanged: () -> Unit,
    report: (String) -> Unit,
) {
    names.forEach { (id, name) ->
        val stored = remember(c, id, keysVersion) { c.secrets.has(id) }
        OutlinedTextField(keys[id].orEmpty(), { keys[id] = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (stored) "Reemplazar clave de $name" else "Clave de $name") }, visualTransformation = PasswordVisualTransformation())
        if (stored) AppTextButton(onClick = {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { c.secrets.put(id, null) }
                    keys.remove(id)
                    onChanged()
                    report("Se quitó la clave de $name.")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("No se pudo quitar la clave de $name: ${e.message}")
                }
            }
        }) { Text("Quitar clave de $name") }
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
