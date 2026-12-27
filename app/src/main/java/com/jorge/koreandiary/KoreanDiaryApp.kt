package com.jorge.koreandiary

import com.jorge.koreandiary.scene.SceneDrawings
import com.jorge.koreandiary.scene.SceneImages
import android.app.Application
import com.jorge.koreandiary.anki.AndroidAnkiBridge
import com.jorge.koreandiary.anki.AnkiMiner
import com.jorge.koreandiary.anki.AnkiSends
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.backup.BackupManager
import com.jorge.koreandiary.backup.StartupRestore
import com.jorge.koreandiary.conversation.ConversationStore
import com.jorge.koreandiary.conversation.ExternalChatStore
import com.jorge.koreandiary.data.DiaryRepository
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.androidKoreanDictionary
import com.jorge.koreandiary.data.db.androidStandardCatalog
import com.jorge.koreandiary.data.db.create
import com.jorge.koreandiary.pronunciation.SoundAlike
import com.jorge.koreandiary.kiwi.KiwiService
import com.jorge.koreandiary.ink.HandwritingRecognizer
import com.jorge.koreandiary.listen.ListenAudioStore
import com.jorge.koreandiary.listen.ListenEngine
import com.jorge.koreandiary.mascot.MascotPack
import com.jorge.koreandiary.reminder.ReminderScheduler
import com.jorge.koreandiary.workbook.WorkbookStore
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.settings.SettingsStore
import com.jorge.koreandiary.srs.SuggestionEngine
import com.jorge.koreandiary.update.Updater
import com.jorge.koreandiary.voice.LiveSession
import com.jorge.koreandiary.sync.*
import okhttp3.OkHttpClient
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Inyección de dependencias manual: suficiente para una app de este tamaño. */
class AppContainer(val app: Application) : DiaryAi {
    override val allowFixedResponses get() = BuildConfig.PRUEBA
    val database = AppDatabase.create(app)
    /** Catálogo estándar del 국립국어원 (en assets); se carga la primera vez que se usa. */
    val catalog = androidStandardCatalog(app.assets)
    /**
     * El 한국어기초사전 (en assets): verifica las palabras nuevas y da formas de diccionario y
     * significados sin IA. Su lista se carga en segundo plano al abrir la app.
     */
    override val dictionary = androidKoreanDictionary(app.assets)
    val study = StudyRepository(database, catalog, dictionary)
    val diary = DiaryRepository(database)
    val suggestions = SuggestionEngine(database.studyDao(), database.memoryDao(), catalog)
    override val settings = SettingsStore(app)
    override val secrets = SecretStore(app)
    val recognizer by lazy { HandwritingRecognizer() }
    val updater = Updater(app)
    val mascotPack = MascotPack(app)
    val workbook = WorkbookStore(app)
    val conversations = ConversationStore(app)
    /** Conversaciones externas (Gemini / ChatGPT / Claude) importadas para Estudio y Anki. */
    val externalChats = ExternalChatStore(java.io.File(app.filesDir, "conversation/external"))
    /** Significado y ejemplos de las sugerencias ya pedidos a la IA. */
    override val explanations = ExplanationStore(app.filesDir)
    /** Modo Escuchar: vive aquí (no en la pantalla) para seguir con la pantalla apagada. */
    val listen by lazy { ListenEngine(this) }
    /** Audio de las últimas escuchas y las marcadas, para volver a oírlas. */
    val listenAudio by lazy { ListenAudioStore(app) }
    /** Cliente OkHttp único para los WebSockets de voz (Conversar y Escuchar). */
    val liveHttpClient: OkHttpClient by lazy { LiveSession.newHttpClient() }

    /** Para trabajos que deben terminar aunque se cierre la pantalla (p. ej. el guardado final). */
    private val appErrors = CoroutineExceptionHandler { _, error ->
        java.util.logging.Logger.getLogger("KoreanDiaryApp").log(java.util.logging.Level.WARNING, "Error no capturado en appScope", error)
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + appErrors)
    val driveAuth: AndroidDriveAuthorization = AndroidDriveAuthorization(app) { driveSync.state.value.email }
    // En Android, DriveSyncJob + ConnectivityManager + onResume manejan la cadencia; no hace falta polling cada 2 min.
    val driveSync: StudySync = StudySync(database, java.io.File(app.noBackupFilesDir, "drive-link.json"),
        "phone", driveAuth, appScope,
        { settings.state.value.let { StudyLevels(it.level, it.grammarLevels, it.vocabTest) } },
        { levels -> settings.update { it.copy(level = levels.level, grammarLevels = levels.grammar, vocabTest = levels.vocabTest) } },
        { workbook.recentLessonGrammar(System.currentTimeMillis()) },
        pollIntervalMs = 0L)
    val anki: AnkiStudyBridge = AndroidAnkiBridge(this)
    val ankiSends = AnkiSends(appScope, anki)

    /** «Buscar con IA» de una gramática y «+ Agregar oración»: siguen aunque salgas de la pantalla (D-20). */
    val grammarSearch = GrammarSearch(appScope, this)
    val miner = SentenceMiner(appScope, this, java.io.File(app.cacheDir, "mining"), java.io.File(app.cacheDir, AnkiMiner.AUDIO_DIR))

    /**
     * Kiwi, el analizador de oraciones: se baja desde Ajustes › Escritura y se carga solo cuando una
     * pantalla lo pide. Sin él todo sigue con el lematizador.
     */
    override val kiwi = KiwiService(app.noBackupFilesDir, appScope)

    /** La imagen de cada escena: la pinta tu servidor de ComfyUI o la eliges tú. */
    val sceneImages = SceneImages(app, appScope) { settings.state.value }

    val onSceneFinished: ((com.jorge.koreandiary.data.db.DiaryPage?) -> Unit)? = sceneImages::onFinished

    /** Lo nuevo de las escenas, dibujado por Claude: entra a la escena viva y a su diccionario. */
    val sceneDrawings = SceneDrawings(app.filesDir, appScope, settings, secrets,
        factoryFiles = { app.assets.list("dibujos").orEmpty().toList() },
        readFactory = { app.assets.open("dibujos/$it").bufferedReader().use { r -> r.readText() } },
    )

    /** Exportar e importar todo a un archivo, y el estado de la copia automática de Google. */
    val backup = BackupManager(app, database, appScope, updater.currentVersionCode, updater.currentVersionName)

    /**
     * Las páginas abiertas dejan aquí su «guarda ya». Lo usa el actualizador: al instalar, Android
     * cierra la app sin pasar por la pantalla, y lo escrito en los últimos segundos se perdía.
     */
    val openPages = java.util.concurrent.CopyOnWriteArraySet<suspend () -> Unit>()

    /** Guarda lo pendiente de cada página abierta. Un fallo en una no frena a las demás. */
    suspend fun saveOpenPages() {
        for (save in openPages) {
            try {
                save()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // La copia y la instalación siguen: la página se guarda igual al salir de ella.
            }
        }
    }

    /**
     * Otro modelo para explicar porque el elegido falló y pulsaste «Probar con …». Dura hasta cerrar
     * la app o cambiar las explicaciones en Ajustes.
     */
    override val explainOverride = MutableStateFlow<ExplainOption?>(null)

    init {
        DriveSyncJob.listen(app, driveSync)
        appScope.launch {
            settings.state.map { Triple(it.level, it.grammarLevels, it.vocabTest) }.distinctUntilChanged().drop(1).collect { driveSync.request() }
        }
        // Antes de instalar cada actualización: primero se guarda lo que estés escribiendo y después
        // va una copia de todo (carpeta elegida o dentro de la app).
        updater.beforeInstall = { info ->
            saveOpenPages()
            backup.backupBeforeUpdate(info.versionName)
        }
        // Y otra vez justo antes de que Android reemplace la app, por lo escrito durante la copia.
        updater.beforeCommit = { saveOpenPages() }
        // La lista del diccionario (~51.000 entradas) se carga ya, para que la primera búsqueda no espere.
        appScope.launch { runCatching { dictionary.warmUp() } }
        // Si cambias en Ajustes quién explica, vale lo que elegiste, no el modelo de reemplazo.
        appScope.launch {
            settings.state.map { it.explainProvider to it.explainModel }.distinctUntilChanged().drop(1).collect { explainOverride.value = null }
        }
    }

    /** «Suena como»: la palabra del diccionario que se escribió como suena (para «Por revisar»). */
    val soundAlike by lazy { SoundAlike(dictionary) }
}

class KoreanDiaryApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Primero: si algo cierra la app, queda anotado para avisarlo en el inicio.
        CrashLog.install(this)
        // Antes de abrir la base o leer ajustes: si hay una copia importada esperando, se pone en su lugar.
        StartupRestore.run(this)
        container = AppContainer(this)
        // Por si el sistema borró la alarma (p. ej. tras forzar el cierre): se vuelve a programar.
        ReminderScheduler.apply(this, container.settings.state.value)
        // Las fotos del workbook viven aparte de las sesiones para no ir a la copia de Google.
        container.appScope.launch { container.workbook.movePhotosOutOfSessions() }
    }
}
