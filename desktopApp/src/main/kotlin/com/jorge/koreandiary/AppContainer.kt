package com.jorge.koreandiary

import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.AnkiSends
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.conversation.ExternalChatStore
import com.jorge.koreandiary.data.*
import com.jorge.koreandiary.data.db.*
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.desktop.DesktopPaths
import com.jorge.koreandiary.desktop.WindowsDriveAuthorization
import com.jorge.koreandiary.desktop.anki.DesktopAnkiAudio
import com.jorge.koreandiary.desktop.anki.DesktopAnkiBridge
import com.jorge.koreandiary.desktop.closeWhenIdle
import com.jorge.koreandiary.sync.*
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.ink.HandwritingRecognizer
import com.jorge.koreandiary.kiwi.KiwiService
import com.jorge.koreandiary.pronunciation.SoundAlike
import com.jorge.koreandiary.scene.SceneDrawings
import com.jorge.koreandiary.scene.SceneImages
import com.jorge.koreandiary.settings.*
import com.jorge.koreandiary.srs.SuggestionEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

class AppContainer(val database: AppDatabase) : DiaryAi {
    // Las correcciones y los últimos trazos pueden terminar después de volver al inicio.
    private val pending = SupervisorJob()
    private val scopeErrors = CoroutineExceptionHandler { _, error ->
        java.util.logging.Logger.getLogger("DesktopAppContainer").log(java.util.logging.Level.WARNING, "Error no capturado en segundo plano", error)
    }
    val appScope = CoroutineScope(pending + Dispatchers.Default + scopeErrors)
    private val services = CoroutineScope(SupervisorJob() + Dispatchers.Default + scopeErrors)
    val catalog = StandardCatalog { lines("standard/$it") }
    override val dictionary = KoreanDictionary { lines("dictionary/$it") }
    val diary = DiaryRepository(database)
    val study = StudyRepository(database, catalog, dictionary)
    val suggestions = SuggestionEngine(database.studyDao(), database.memoryDao(), catalog)
    override val settings = SettingsStore()
    override val secrets = SecretStore()
    override val explanations = ExplanationStore(DesktopPaths.files)
    override val kiwi = KiwiService(DesktopPaths.dataDir, services)
    override val explainOverride = MutableStateFlow<ExplainOption?>(null)
    override val allowFixedResponses = true
    val recognizer = HandwritingRecognizer()
    val sceneImages = SceneImages(DesktopPaths.files)
    val onSceneFinished: ((DiaryPage?) -> Unit)? = null
    val sceneDrawings = SceneDrawings(DesktopPaths.files, appScope, settings, secrets, observations = services,
        factoryFiles = { lines("dibujos/index.txt") }, readFactory = { lines("dibujos/$it").joinToString("\n") })
    val workbook = ImportedLessons(File(DesktopPaths.files, "workbook"))
    /** Conversaciones externas (Gemini / ChatGPT / Claude) importadas para Estudio y Anki. */
    val externalChats = ExternalChatStore(File(DesktopPaths.files, "conversation/external"))
    val driveAuth = WindowsDriveAuthorization(secrets)
    @Volatile private var requestDriveSync: () -> Unit = {}
    private val ankiAudio = DesktopAnkiAudio(
        cacheDir = File(DesktopPaths.dataDir, DesktopAnkiAudio.CACHE_SUBDIR),
        settings = { settings.state.value },
        geminiKey = { secrets.get(SecretStore.GEMINI_KEY) },
        allowFixedResponses = allowFixedResponses,
    )
    private val desktopAnki = DesktopAnkiBridge(
        File(DesktopPaths.dataDir, "anki-status.json"),
        dictionary,
        catalog,
        kiwi,
        onSnapshotChanged = { requestDriveSync() },
        audio = ankiAudio,
    )
    val anki: AnkiStudyBridge = desktopAnki
    val ankiSends = AnkiSends(appScope, anki)
    /** «Buscar con IA» de una gramática y «+ Agregar oración»: siguen aunque salgas de la pantalla (D-20). */
    val grammarSearch = GrammarSearch(appScope, this)
    val miner = SentenceMiner(appScope, this, File(DesktopPaths.dataDir, "cache/mining"), File(DesktopPaths.dataDir, DesktopAnkiAudio.CACHE_SUBDIR))
    val driveSync = StudySync(database, File(DesktopPaths.dataDir, "drive-link.json"), "desktop", driveAuth, services,
        { settings.state.value.let { StudyLevels(it.level, it.grammarLevels, it.vocabTest) } },
        { levels -> settings.update { it.copy(level = levels.level, grammarLevels = levels.grammar, vocabTest = levels.vocabTest) } },
        ankiStatus = { desktopAnki.encodedForSync() })
    /** «Suena como»: la palabra del diccionario que se escribió como suena (para «Por revisar»). */
    val soundAlike by lazy { SoundAlike(dictionary) }
    init {
        requestDriveSync = driveSync::request
        services.launch {
            driveSync.ankiStatus.collect { desktopAnki.absorbSynced(it) }
        }
        services.launch {
            settings.state.map { Triple(it.level, it.grammarLevels, it.vocabTest) }.distinctUntilChanged().drop(1).collect { driveSync.request() }
        }
        // La lista del diccionario (~51.000 entradas) se carga ya: el repaso rápido y «Por revisar» no esperan.
        services.launch { runCatching { dictionary.warmUp() } }
        // Si cambias en Ajustes quién explica, vale lo que elegiste, no el modelo de «Probar con …» (como en el celular).
        services.launch {
            settings.state.map { it.explainProvider to it.explainModel }.distinctUntilChanged().drop(1).collect { explainOverride.value = null }
        }
    }
    val openPages = CopyOnWriteArraySet<suspend () -> Unit>()

    private fun lines(path: String): List<String> =
        requireNotNull(javaClass.getResourceAsStream("/$path")) { "Falta el recurso $path" }
            .bufferedReader(Charsets.UTF_8).use { it.readLines() }

    suspend fun close() {
        try {
            for (save in openPages) runCatching { save() }
            pending.complete()
            // Evitar que una llamada HTTP larga (p. ej. Claude) congele el cierre indefinidamente.
            withTimeoutOrNull(15_000L) { pending.join() }
            pending.cancel()
        } finally {
            runCatching { withTimeoutOrNull(5_000L) { services.coroutineContext.job.cancelAndJoin() } }
            runCatching { kiwi.close() }
            runCatching { database.closeWhenIdle() }
        }
    }
}

/** La gramática reciente de los cuadernos que viajaron en la copia del celular. */
class ImportedLessons(private val root: File) {
    suspend fun recentLessonGrammar(now: Long): List<String> = withContext(Dispatchers.IO) {
        val since = now - 14L * 24 * 60 * 60 * 1000
        root.listFiles().orEmpty().mapNotNull { dir ->
            runCatching { JSONObject(File(dir, "session.json").readText()) }.getOrNull()
        }.filter { it.optLong("createdAt") >= since }.sortedByDescending { it.optLong("createdAt") }.flatMap { session ->
            val list = session.optJSONArray("focusList")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i).trim().takeIf { it.isNotEmpty() }
                }
            }.orEmpty()
            list.ifEmpty {
                session.optString("focus").trim().takeIf { it.isNotEmpty() }?.let(::listOf)
                    ?: session.optJSONArray("detectedFocus")?.let { arr ->
                        (0 until arr.length()).mapNotNull { i ->
                            if (arr.isNull(i)) null else arr.optString(i).trim().takeIf { it.isNotEmpty() }
                        }
                    }?.takeIf { it.isNotEmpty() }
                    ?: runCatching { WorkbookParser.parseHints(session.getString("hintsRaw")).grammar.filter { it.focus }.map { it.form } }.getOrDefault(emptyList())
            }
        }.map(String::trim).filter(String::isNotEmpty).distinct()
    }
}
