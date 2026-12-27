# Registro de decisiones (ADR)

Este documento guarda **qué** se decidió con Jorge, **por qué** se eligió ese camino (incluyendo alternativas descartadas) y **dónde tocar el código** si en el futuro cambia su rutina o quiere ajustar algo.

> **Regla para futuros agentes:** antes de cambiar el comportamiento de Estudio, Anki, sugerencias FSRS, integridad léxica o sincronización, lee la decisión correspondiente aquí. Si tomas una decisión de producto o arquitectura nueva con Jorge, agrégala al final con fecha, motivo y archivos.

---

## D-01 · Congelar (no eliminar) «Repaso rápido»
- **Fecha:** 2026-12-06 · **Commit:** `f360bca`
- **Contexto:** En la rutina actual de Jorge, el repaso rápido de reconocimiento lo cubre **Anki** (con minado desde Maru / `koreanOCR`), que es más ágil y le ayuda mejor a recordar a partir de contextos reales de lectura y medios.
- **Decisión:** No eliminar la pantalla ni la lógica de `QuickReviewScreen`, sino **retirarla del protagonismo** y dejarla discreta al pie de `Estudio › Resumen` con la nota *«Práctica rápida en la app (en pausa mientras usas Anki)»*.
- **Opciones descartadas:**
  - *Eliminarla por completo:* se descartó porque el código, el cloze de diccionario y los tests (`DesktopSmokeTest`, `QuickReviewScreen`) ya funcionan bien y Jorge podría retomarla más adelante (por ejemplo, para practicar escritura manuscrita de oraciones concretas).
- **Cómo cambiarlo en el futuro:**
  - Para reactivarla como acción principal, basta con mover el botón `Repaso rápido` arriba en `SummaryTab` dentro de `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/StudyScreen.kt`.

---

## D-02 · Alcance de Anki: mazos propios bajo `Coreano` + solo maduras de `Evita` (sin `::Sentences`)
- **Fecha:** 2026-12-06 (actualizada el mismo día con datos reales de Evita) · **Commits:** `f360bca` y siguiente
- **Contexto:** El perfil de Anki de Jorge contiene mazos antiguos de un estudio viejo (`3A::*`, `korean::*`), mazos prearmados (`Coreano::Korean Vocabulary by Evita` con 6.500 tarjetas donde 6.412 son nuevas y 83 maduras, más `Coreano::Korean Grammar Sentences by Evita`) y sus mazos propios actuales (`Coreano::2 Media::Words`, `Coreano::4A::Words`, etc.).
- **Decisión:**
  - En **mazos propios bajo `Coreano`** (`Coreano::2 Media::Words`, `Coreano::4A::Words`, etc., excluyendo `::Sentences`): cuentan todas las etapas (**Nueva**, **En repaso** y **Madura**).
  - En **`Coreano::Korean Vocabulary by Evita`**: cuentan **únicamente las tarjetas Maduras (≥ 21 días) y activas** (`prop:ivl>=21 -is:suspended` en AnkiConnect). Las miles de tarjetas nuevas, en aprendizaje o suspendidas se ignoran por completo, y `Korean Grammar Sentences by Evita` queda siempre excluido.
  - Si una palabra existe a la vez en un mazo propio y en `Evita`, **siempre gana el mazo propio** (y la etapa más alta). Una tarjeta **Nueva** en Evita no bloquea enviarla a un mazo propio, pero una **Madura** en Evita sí evita duplicarla.
  - Se reconocen notas `Maru Korean` (campo `Word`) y `Korean Vocab` (campo `Korean`).
  - **No se traen** vencimientos diarios ni cantidad de fallos (*lapses*) de Anki a KoreanDiary: las dos apps miden habilidades distintas (Anki mide **reconocimiento**; KoreanDiary mide **producción escrita**), así que mezclar métricas de fallos ensuciaría el FSRS del diario.
- **Opciones descartadas:**
  - *Leer toda la colección de Anki:* descartado porque arrastraría vocabulario del estudio antiguo con el que Jorge quiere empezar limpio.
  - *Excluir Evita del todo (versión inicial de `f360bca`):* al revisar el mazo real por AnkiConnect se vio que solo 83 de 6.500 tarjetas estaban maduras y con hangul limpio; incluir solo las maduras permite activar por escrito lo ya fijado en Evita y evitar duplicados sin arrastrar las 6.412 nuevas.
  - *Incluir «En repaso» de Evita:* se prefirió exigir Madura (≥ 21 días) para asegurar que solo entra lo realmente consolidado en memoria pasiva.
- **Cómo cambiarlo en el futuro:**
  - Reglas de filtrado (`isOwnVocabDeck`, `isEvitaVocabDeck`, `acceptsCard`, `MATURE_INTERVAL_DAYS = 21`): `shared/src/commonMain/kotlin/com/jorge/koreandiary/anki/AnkiStatus.kt` (`AnkiDecks`).
  - Consulta optimizada en AnkiConnect (PC): `desktopApp/src/main/kotlin/com/jorge/koreandiary/desktop/anki/AnkiConnectClient.kt`.

---

## D-03 · Integración bidireccional Estudio ↔ Anki (Opción B) y sincronización vía Drive
- **Fecha:** 2026-12-06 · **Commit:** `f360bca`
- **Contexto:** Jorge usa Anki principalmente en la PC (AnkiConnect en `127.0.0.1:8765`) y también AnkiDroid en el celular; quería saber qué palabras de Estudio están en Anki y en qué etapa, poder traer a KoreanDiary palabras minadas en Anki para que se las sugiera al escribir, y poder mandar palabras de Estudio hacia Anki en un mazo configurable.
- **Decisión (Opción B — visibilidad + control manual):**
  - **Tres botones explícitos con responsabilidades separadas** (para evitar sorpresas):
    1. **«Actualizar Anki»** (en Resumen): **solo lee** tus mazos propios de `Coreano`, actualiza la etapa (`Nueva` / `En repaso` / `Madura`) de las palabras que ya están en Estudio y cuenta cuántas palabras nuevas de Anki aún no están en Estudio.
    2. **«Traer N de Anki»** (en Resumen): **Anki → KoreanDiary**. Importa a Estudio (con `source = ItemSource.ANKI`) las palabras nuevas detectadas en Anki para que entren a las sugerencias del diario, y actualiza etapas al mismo tiempo.
    3. **«Mandar a Anki»** (en el detalle de cada palabra en Vocabulario que aún no está en Anki): **KoreanDiary → Anki**. Crea una nota `Maru Korean` en el mazo destino configurable (`AppSettings.ankiWordDeck`, por defecto `Coreano::<tu nivel>::Words`, modificable en Estudio › Resumen con el botón **«Cambiar»**).
  - **Sincronización PC → Celular sin cambiar el esquema de Room:** la PC sube la foto resumida de Anki en Drive bajo la clave `anki/status` como arreglo JSON (`StudyExchange` / `StudySync`). El celular la absorbe y la combina con las tarjetas nuevas que envíe localmente por AnkiDroid (`AnkiSnapshot.merge`, conservando siempre la etapa más alta para que Android nunca degrade una tarjeta `Madura` reportada por la PC).
- **Opciones descartadas:**
  - *Opción A (solo lectura):* se quedaba corta porque no permitía traer palabras minadas a las sugerencias ni mandar desde Estudio.
  - *Opción C (sincronización automática silenciosa en cada apertura):* se descartó para que ninguna palabra entre a Estudio ni se cree en Anki sin intención explícita de Jorge.
  - *Nueva tabla o columna en Room para estado de Anki:* innecesario; el snapshot es caché derivada de Anki y guardarlo en archivo local + evento `anki/status` en Drive evita migraciones de esquema.
- **Cómo cambiarlo en el futuro:**
  - Contrato y merge de etapas: `shared/src/commonMain/kotlin/com/jorge/koreandiary/anki/AnkiStatus.kt`, `AnkiStudyBridge.kt`.
  - Puentes de plataforma: `desktopApp/.../anki/DesktopAnkiBridge.kt` y `app/.../anki/AndroidAnkiBridge.kt`.
  - UI del panel: `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/StudyAnkiPanel.kt`.

---

## D-04 · Filosofía A equilibrada en sugerencias (`SuggestionEngine`)
- **Fecha:** 2026-12-06 · **Commit:** `f360bca`
- **Contexto:** Al traer palabras minadas de Anki (p. ej. de juegos o ficción como `헬레틱` junto a palabras cotidianas como `의도` o `장점`), surgió un dilema importante: si priorizábamos ciegamente lo «Maduro en Anki», ¿desplazaría palabras cotidianas más útiles y rompería FSRS?
- **Decisión (Filosofía A — FSRS puro primero, equilibrio en palabras nunca usadas):**
  1. **FSRS de KoreanDiary no se toca para palabras ya usadas en el diario:** lo vencido o urgente en FSRS siempre tiene prioridad absoluta (hasta 4 cupos de 6). El propósito de FSRS sigue intacto.
  2. **Solo se ordenan los cupos de palabras «nunca usadas» en el diario** (`newWordsPerPage`, por defecto 2 de 6):
     - **Nivel 1:** Cotidianas (presentes en el catálogo estándar del 국립국어원, `1급`–`6급`, empezando por `≤ tu nivel`) **y Maduras o En repaso en Anki** → ya las reconoces, toca activarlas produciéndolas por escrito.
     - **Nivel 2:** Cotidianas del estándar **sin Anki** → nunca quedan enterradas por jerga minada.
     - **Nivel 3:** Cotidianas del estándar **Nuevas en Anki** → todavía no las estudiaste ahí, esperan un poco.
     - **Nivel 4:** Palabras **fuera del estándar** (jerga de ficción, términos muy raros o técnicos como `헬레틱`), incluso si están Maduras en Anki → aparecen recién cuando ya cubriste las cotidianas disponibles (o siempre puedes usarlas libremente).
  - **Opción A.** Las dos plazas de `newWordsPerPage` son el mínimo reservado cuando hay suficientes palabras nunca usadas y muchas vencidas. Si las vencidas dejan plazas libres, se ocupan con más palabras nunca usadas antes de recurrir a las que todavía no vencen.
  - **Proxy de «cotidiano»:** se usa el catálogo oficial del 국립국어원 (`assets/standard/vocab.tsv`, 10.635 palabras en niveles 1–6), ya incluido en la app sin dependencias ni IA.
  - **Determinismo entre equipos:** se ordena por `baseForm` antes de barajar con la semilla diaria (`DriveStudyTest.dailyPicksAreIndependentOfLocalRowNumbers`) para que PC y celular saquen las mismas sugerencias del día independientemente de los IDs internos de SQLite.
- **Opciones descartadas:**
  - *Priorizar todo lo Maduro en Anki sin distinguir estándar vs. fuera del estándar:* descartado porque llenaría el diario de vocabulario de videojuegos/ficción antes que palabras cotidianas.
  - *Descargar una lista de frecuencia externa nueva:* descartado porque el catálogo estándar del 국립국어원 ya resuelve «cotidiano por nivel» localmente.
- **Cómo cambiarlo en el futuro:**
  - Ranking de unseen: `SuggestionEngine.rankUnseenWords(...)` en `shared/src/commonMain/kotlin/com/jorge/koreandiary/srs/SuggestionEngine.kt`.
  - Pruebas de regresión: `StudyAnkiFeatureTest.suggestionEnginePhilosophyAPreservesFsrsAndPrioritizesEverydayOverFictionJargon`.

---

## D-05 · Rediseño responsivo de Estudio (2 columnas PC / 1 columna móvil + CRUD completo)
- **Fecha:** 2026-12-06 · **Commit:** `f360bca`
- **Contexto:** `StudyScreen` estaba acotado a un solo ancho estrecho incluso en monitor de PC, no permitía agregar palabras ni gramática a mano ni editar/borrar gramática, ocultaba `variants` y `example`, y mezclaba filtros limitados.
- **Decisión:**
  - Unificar el rediseño en `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/StudyScreen.kt` (compartido entre Windows y Android):
    - En ancho ≥ 860 dp (PC): **2 columnas** en Resumen y vista **maestro-detalle** en Vocabulario y Gramática (hasta 1240 dp).
    - En pantallas estrechas (celular): **1 columna** con detalle desplegable al tocar la fila.
  - CRUD completo de palabras y gramática (`+ Agregar`, `Editar`, `Quitar de mi lista`) con autocompletado desde el diccionario integrado y respaldo en `StudyRepository`.
  - Filtros combinables (Anki, Diario, Tipo, Nivel, búsqueda) y ordenamiento (A–Z, urgencia FSRS, fallos, nivel / agrupado por nivel y unidad).
  - En `ProgressScreen.kt`: la tarjeta de memoria FSRS muestra explícitamente las palabras **sin usar**, y «Lo que más te cuesta» abre directamente el ítem al tocarlo.
- **Cómo cambiarlo en el futuro:**
  - Breakpoint de escritorio (`860.dp`), pestañas y maestro-detalle: `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/StudyScreen.kt`.
  - Diálogos de edición: `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/StudyEditorDialogs.kt`.

---

## D-06 · Escudo de integridad léxica (Paquete 1 — Workbook, Estudio y Anki)
- **Fecha:** 2026-12-06 · **Commit:** `6f89ffc`
- **Contexto:** A Jorge le preocupaba (con razón) un riesgo crítico al aprender un idioma: que por un error de escritura o una mala lectura de OCR entre a Estudio o se envíe a Anki una palabra o gramática inexistente y termine memorizando algo erróneo. Aunque el diario y la importación ya filtraban palabras hacia «Por revisar», quedaban 6 huecos abiertos (Workbook → Anki, alta manual en Workbook, `+ Agregar`/`Editar` palabra y gramática en Estudio, «Mandar a Anki», auditoría de la lista existente y jerarquía en «Por revisar»).
- **Decisión:**
  - Crear un verificador único y 100 % offline (`LexicalIntegrity` en `:shared`) respaldado por `한국어기초사전` (51.027 entradas) + el catálogo estándar + `SoundAlike`.
  - **Confirmación en dos pasos en lugar de bloqueo duro:** si una palabra/gramática no existe en el diccionario ni en el estándar, la app frena, avisa en rojo y sugiere correcciones de 1 toque (tanto por sonido parecido como forma base si escribió una conjugación como `먹었어요 → 먹다`), pero permite confirmar explícitamente (**«Guardar de todos modos»** / **«Agregar igual»** / **«Mandar de todos modos»**) para no impedir términos legítimos propios o de ficción (`헬레틱`).
  - **Workbook → Anki:**
    - Las palabras leídas de fotos que no existen en el diccionario/estándar quedan `verified = false` y **nunca vienen preseleccionadas** (`preselected = false`).
    - El alta manual en Workbook (`WorkbookViewModel.addManualWord`) se verifica **antes** de gastar una llamada a la IA para pedir traducción en inglés.
    - También cruza duplicados contra el snapshot sincronizado de `Coreano` (no solo notas `Maru Korean` locales de AnkiDroid).
    - `WorkbookCards.studyWordCard` coloca el significado español únicamente en `MeaningEs` (`meaningEn = ""`) para que la plantilla de `Maru Korean` no lo imprima duplicado en el reverso.
  - **Estudio:**
    - Filtro de auditoría **«Sin diccionario (N)»** en Vocabulario + etiqueta `No en dicc.` (solo aparece si existe al menos una palabra sin verificar en la lista, para cero ruido visual cuando está limpia).
    - **«Por revisar»** promueve `Usar «…»` como botón principal relleno cuando existe una corrección verificada y pide confirmación antes de aprobar en bruto una palabra ausente del diccionario.
- **Opciones descartadas:**
  - *Bloqueo absoluto sin excepción:* descartado porque impediría guardar vocabulario legítimo de videojuegos, nombres propios o neologismos que Jorge sí encuentra al leer (`헬레틱`).
  - *Verificar con la IA cada palabra escrita:* descartado por costo, latencia y porque la IA puede alucinar definiciones para palabras inventadas.
- **Cómo cambiarlo en el futuro:**
  - Reglas de verificación: `shared/src/commonMain/kotlin/com/jorge/koreandiary/dictionary/LexicalIntegrity.kt` y `LexicalIntegrityTest.kt`.
  - UI de diálogos y auditoría: `StudyEditorDialogs.kt`, `StudyScreen.kt`, `WorkbookCards.kt`, `WorkbookViewModel.kt`, `WorkbookAnki.kt`.

---

## D-07 · Contraste local sobre las correcciones de la IA (Paquete 2 — Diario/Escenas y Workbook)
- **Fecha:** 2026-12-06 · **Commit:** `6f89ffc`
- **Contexto:** No basta con validar lo que escribe el usuario: la IA también puede devolver una palabra mal escrita o inventada dentro de una corrección, sugerencia «más natural» o respuesta modelo.
- **Decisión:**
  - Auditar localmente en segundo plano (`Dispatchers.Default`, sin IA ni red) cada texto coreano sugerido por la IA en **Diario / Escenas** (`PageScreen.kt`) y **Workbook** (`WorkbookScreens.kt`) mediante `CorrectionIntegrityNote` + `LexicalIntegrity.auditSentence`.
  - **Silencioso cuando todo está bien:** si todas las palabras se verifican contra el diccionario local, no se muestra nada (cero ruido). Solo aparece `Revisar en diccionario: «…» no aparece en 한국어기초사전` (con pista `SoundAlike` si aplica) cuando un token no se pudo comprobar.
  - **Respeto de memoria en el diario:** usa `container.kiwi.loadedOrNull()` (nunca `analyzer()`), para aprovechar Kiwi si ya está en RAM pero no cargar 230 MB al abrir una página del diario; sin Kiwi compensa con `Lemmatizer`, terminaciones verbales largas (`EXTRA_VERB_ENDINGS`), auxiliares pegados sin espacio y sustantivos compuestos de 2+2 sílabas.
  - **Inspección directa en 1 toque:** en Diario y Escenas las palabras coreanas dentro de las correcciones ahora son tocables (`TappableKoreanText`, `CorrectionChangeText`) y abren `OfflineWordLookupDialog` con la entrada real de `한국어기초사전` y «Desglosar oración» sin gastar IA.
- **Opciones descartadas:**
  - *Pedir una segunda pasada a otra IA para verificar correcciones:* demasiado lento y costoso; el diccionario integrado de 51.027 entradas ya cubre la integridad léxica al instante.
  - *Marcar toda palabra con un ícono verde de «verificado»:* descartado por ruido visual en un panel compacto (190 dp).
- **Cómo cambiarlo en el futuro:**
  - Heurísticas de reconocimiento y excepciones (p. ej. si alguna conjugación rara da falso positivo): `LexicalIntegrity.auditSentence` en `shared/src/commonMain/kotlin/com/jorge/koreandiary/dictionary/LexicalIntegrity.kt` + pruebas en `LexicalIntegrityTest.kt`.
  - Componentes UI: `shared/src/diaryUi/kotlin/com/jorge/koreandiary/ui/CorrectionIntegrity.kt`.

---

## D-08 · Infraestructura Windows y Google Cloud (Drive Sync)
- **Fecha:** 2026-12-06 · **Commit:** `b1f77b3`
- **Decisiones operativas que conviene no olvidar:**
  - **Selectores de archivo en escritorio (`DesktopDialogs.kt`):** todo selector modal nativo (`FileDialog`) se lanza vía `awaitSwingDialog` (`SwingUtilities.invokeLater`) fuera del despacho de clics de Compose/Skiko. Abrir un diálogo modal síncrono dentro de un `onClick` de Compose provoca reentrada en `FlushCoroutineDispatcher.flush()` (`CoroutinesInternalError`), como pasó originalmente con «Conectar con Google».
  - **Google Cloud OAuth para Drive Sync:**
    - Los clientes OAuth de **Android** (paquete `com.jorge.koreandiary` + SHA-1 del `debug.keystore`) y de **Escritorio** deben vivir en el **mismo proyecto de Google Cloud** para compartir el `appDataFolder` oculto de Drive; Google impide registrar el mismo `(packageName, SHA-1)` en dos proyectos distintos.
    - Mientras la pantalla de consentimiento esté en modo **Prueba**, solo las cuentas listadas en *Usuarios de prueba* pueden iniciar sesión y el *refresh token* de Escritorio caduca cada 7 días; pasarla a **Producción** (o mantener la cuenta en prueba sabiendo el límite) resuelve el acceso habitual.
  - **Entorno local y CI:** nunca incluir el cambio preexistente de permisos de `gradlew` en commits. En GitHub Actions, cada push a `main` dispara `Escritorio` (release `escritorio`) y `APK` (release `latest`).

---

## D-09 · Proporciones de la página del Diario/Escenas en monitores anchos de PC
- **Fecha:** 2026-12-06
- **Contexto:** Al maximizar la app de Windows en un monitor ancho (p. ej. 2560×1440), `PageScreen` le daba `Modifier.weight(1f)` sin tope a la columna lateral izquierda (`SUGERENCIAS`) y dejaba la hoja fija en `660 dp` contra el borde derecho: ~74 % de la pantalla quedaba como vacío negro y ~26 % era la hoja apretada a la derecha.
- **Decisión:**
  - En modo lado a lado (`sideBySide`), acotar el panel lateral izquierdo a un máximo de `460 dp` (conservando el comportamiento exacto de Android en horizontal) y entregar `Modifier.weight(1f)` al área de escritura derecha.
  - En escritorio, ampliar el ancho preferido de la hoja a `820 dp` (`DesktopPage.kt`: `rememberPaperWidth()`) y, cuando el panel derecho es más ancho que la hoja, mostrar la **hoja de cuaderno centrada** sobre fondo neutro (`surfaceContainerLowest`) con bordes verticales finos (`outlineVariant`) y la barra inferior alineada al ancho de la hoja.
  - En modo `sideBySide`, las sugerencias se envuelven en `FlowRow` (todas visibles sin scroll horizontal) y las tarjetas de explicación/correcciones admiten más alto (`460 dp` / `480 dp`).
- **Opciones descartadas:**
  - *Estirar la hoja a todo el ancho del monitor (2000+ dp):* descartado porque rompe las proporciones con las páginas importadas del celular (donde `lineRatio` escala renglones y trazos respecto a `paperWidth`).
- **Cómo cambiarlo en el futuro:**
  - Ancho preferido de escritorio: `rememberPaperWidth()` en `desktopApp/src/main/kotlin/com/jorge/koreandiary/ui/page/DesktopPage.kt`.
  - Tope del panel lateral y centrado de la hoja: `PageScreen.kt` (`BoxWithConstraints` y `paperAndTools`).

---

## D-10 · Lectura híbrida y configurable de letra manuscrita con IA (imagen)
- **Fecha:** 2026-12-06
- **Contexto:** En Android la app reconoce trazos con **ML Kit Digital Ink** (`ko`), pero Google no publica ML Kit para Windows/PC. En escritorio la app usa **Windows Ink (`Microsoft 한글 필기 인식기`)** vía un puente en Rust (`desktop/prueba-reconocedor`), cuya precisión en coreano manuscrito es inferior (p. ej. leía `일요일을` como `이요있음`, `보내고 있었어요` como `보내고있 있어요`, `먼저` como `먼지`, `싼것` como `선것` e `일요일이었는데` como `일운일이었는데`).
- **Decisión (híbrida + configurable):**
  - **Botón bajo demanda «Releer con IA (imagen)»** dentro del diálogo «¿Esto es lo que escribiste?» (`ConfirmDialog` en `PageScreen.kt`), visible siempre que la página tenga tinta manuscrita y haya al menos una API configurada (Gemini, Azure o Claude). Convierte la hoja en un PNG de alto contraste (tinta oscura sobre papel blanco, recortado al contenido escrito y con margen: `renderSheetPng` en `DesktopPage.kt` y `AndroidPage.kt`) y pide a la IA una transcripción literal que reemplaza el texto del cuadro.
  - **Ajuste opcional en Ajustes › Escritura (`AppSettings.aiHandwritingRead = false`):** *«Leer tu letra con IA al pulsar «Revisar» (imagen)»*. Activado, «Revisar» lee directamente la imagen con la IA y, si falla o no hay red, respalda automáticamente al reconocedor local (Windows Ink / ML Kit) informando el motivo.
  - **Transcripción estrictamente literal (`Prompts.transcribeHandwriting` + `HandwritingTranscriptionParser`):** el prompt prohíbe corregir faltas de ortografía, vocales, 받침 o sílabas repetidas (`충국`, `식딩`, `점점심에`, `어버지만`, `주물해야`), para que el paso posterior de corrección vea y enseñe los errores reales del estudiante.
  - **Selección de modelo (`DiaryAi.handwritingReadOption`):** reutiliza `WorkbookPractice.models(...)` — el proveedor elegido por defecto si es una API (con `explainModel` en Gemini, más capaz para leer trazos que el modelo liviano) y, si el proveedor por defecto es «Compartir con un chat», la primera API configurada. Cuenta en el límite diario del proveedor.
  - **Límite de alcance:** **«Verificar»**, **«Actualizar»** y la **escena viva** siguen usando el reconocedor local (Windows Ink / ML Kit), sin red ni tokens. Cuando «Releer con IA» se usa después del reconocedor local, `recognizedForReview` conserva la lectura local original para que «Verificar» compare correctamente las reescrituras.
- **Opciones descartadas:**
  - *Reemplazar Windows Ink por PaddleOCR / EasyOCR local:* orientados a texto impreso, no a trazo manuscrito suelto.
  - *Correr un VLM o TrOCR local (Ollama/ONNX):* demasiado pesado en disco/RAM y lento sin GPU dedicada para el uso diario.
  - *Enviar siempre la imagen a la IA sin opción local:* descartado para no depender de internet ni gastar cuota cuando la lectura local basta (o en Android donde ML Kit ya es muy preciso).
- **Cómo cambiarlo en el futuro:**
  - Prompt y parser literal: `Prompts.transcribeHandwriting()` en `shared/src/commonMain/kotlin/com/jorge/koreandiary/ai/Prompts.kt`, `HandwritingTranscriptionParser` en `Parsers.kt` y pruebas en `HandwritingTranscriptionTest.kt`.
  - Flujo híbrido y respaldo local: `PageViewModel.kt` (`review`, `rereadWithAi`, `readHandwritingWithAi`) y `ConfirmDialog` en `PageScreen.kt`.
  - Renderizado PNG de hoja: `renderSheetPng` en `DesktopPage.kt` y `AndroidPage.kt`.
  - Ajuste y persistencia: `AppSettings.aiHandwritingRead`, `DesktopSettings.kt`, `DiarySettings.kt`, `Settings.kt` y `SettingsScreen.kt`.

---

## D-11 · Zoom vectorial y desplazamiento cómodo de la hoja en PC
- **Fecha:** 2026-12-06
- **Contexto:** Tras centrar la hoja de 820 dp en monitores anchos de PC (D-09), quedaba espacio vacío aprovechable a izquierda y derecha y, en pantallas altas (p. ej. 1440p), con 8 líneas escritas + 6 líneas extra no se superaba el alto visible (`maxOffset = 0`), impidiendo bajar la hoja con la rueda del ratón para escribir a media altura; además la rueda solo respondía dentro de la hoja y no en los márgenes laterales.
- **Decisión:**
  - **Zoom puramente visual y vectorial en PC (`pageZoomEnabled = true`, rango 75 %–250 %, recordado en `AppSettings.pageZoom` / `preferencias-pc.json`):** `InkCanvas` escala la vista en GPU (`translate` + `scale(zoom, Offset.Zero)`) y proyecta las coordenadas del lápiz/borrador/`+ Línea` de vuelta al espacio lógico de la hoja (`(p + offset) / zoom`). Así la hoja crece hacia el espacio libre de los lados sin mutar los trazos, sin tocar `lineRatio`, sin reescribir la base ni perder precisión al sincronizar/abrir en el celular.
  - **Controles en la barra inferior de PC:** `−`, porcentaje actual (tocar alterna entre 100 % y ajustar al ancho), `+` y **«Ancho»** (llena todo el ancho del panel derecho en un clic), además de **`Ctrl + rueda`** anclado a la posición vertical del cursor (`InkScrollState.keepAnchorOnZoom`).
  - **Scroll completo y cómodo en PC:**
    - La rueda del ratón responde sobre **todo el panel derecho** (hoja y márgenes vacíos a los lados), con `Shift + rueda` (o desplazamiento horizontal) cuando el zoom supera el ancho disponible.
    - `inkContentHeight(..., scrollBeyondContent = true)` deja al menos ~85 % de la altura visible libre debajo de lo último escrito/revisado para poder subir siempre el renglón activo a la zona cómoda del monitor.
    - Barras de desplazamiento arrastrables (`InkVerticalScrollbar` y `InkHorizontalScrollbar`) en los bordes del área de escritura cuando el contenido excede la vista.
  - **Cero impacto en Android:** `pageZoomEnabled = false` en `AndroidPage.kt` mantiene intacto el lienzo y la barra del celular.
- **Opciones descartadas:**
  - *Agrandar `paperWidth` lógico al hacer zoom (vía `onCanvasSized`):* descartado porque escalaría los trazos en cada paso del zoom, acumularía error de redondeo, reescribiría la base y rompería las proporciones con el celular.
- **Cómo cambiarlo en el futuro:**
  - Rango/pasos de zoom, barras arrastrables y gestos de rueda: `PageScreen.kt` (`MIN_ZOOM`, `MAX_ZOOM`, `ZOOM_STEP`, `wheelScroll`, `InkVerticalScrollbar`, `InkHorizontalScrollbar`).
  - Transformación vectorial y altura de scroll: `InkCanvas.kt` (`InkScrollState`, `inkContentHeight`, `InkCanvas`).
  - Persistencia PC: `AppSettings.pageZoom` y `DesktopSettings.kt`.

---

## D-12 · Registro fiel de práctica/fallos, reemplazo opcional y visibilidad reciente
- **Fecha:** 2026-12-07
- **Contexto:** Al auditar el registro real de repasos en `korean_diary.db` tras revisar una página del diario tres veces (primera vez con texto mal leído por Windows Ink, segunda tras corregir la lectura y tercera tras reescribir), se detectaron cuatro problemas:
  1. `MemoryDao.failedSince` filtraba solo `kind = 'incorrecto'` y perdía todos los fallos en palabras/gramáticas nuevas (`kind = 'descubierta'` con `rating = 1`), que eran más de la mitad de los errores reales de escritura.
  2. Las correcciones casi siempre quedaban con `itemId = null` porque el prompt no explicaba `item_id` y `applyCorrectionNow` no las cruzaba contra `usados`, dejando vacía la sección «Te corrigieron» en Estudio.
  3. Re-revisar una página cuya primera lectura había fallado dejaba congelados falsos fallos (porque `alreadyCounted` saltaba esos ítems), pero reemplazarlos automáticamente en toda re-revisión habría borrado fallos reales al re-revisar una reescritura corregida.
  4. No existía una vista para inspeccionar qué palabras/gramáticas acababa de registrar el diario/escena ni un orden por uso reciente en Estudio.
- **Decisión:**
  - **Prioridad de fallos (`MemoryDao.failedSince`):** incluir `kind = 'incorrecto' OR (kind = 'descubierta' AND rating = 1)` para capturar todos los fallos reales al escribir/hablar (conocidos y nuevos), manteniendo fuera preguntas de Escuchar y Repaso rápido según sus pruebas (`ConversationReviewCountsTest`, `ClozeTest`).
  - **Precisión del prompt y enlace automático de correcciones:** `Prompts.correction` exige marcar `"ok": false` solo en el ítem que falló (no en palabras correctas de la misma oración) y explica `item_id`; además `StudyRepository.applyCorrectionNow` resuelve `usados` primero y enlaza automáticamente cada corrección sin `item_id` mediante `StudyRepository.matchCorrectionItem` (sin culpar palabras sanas en omisiones de partículas).
  - **Reemplazo explícito en re-revisión (`replaceReview: Boolean = false`):** por defecto, re-revisar sigue sumando solo lo nuevo (conservando tus fallos reales del primer intento y `ReviewAgainTest`). Cuando la página ya fue revisada, *«¿Esto es lo que escribiste?»* muestra la casilla opcional **«Reemplazar el repaso anterior de esta página»**; al marcarla, borra los `review_events` de esa página, recalcula `memory_states` desde el historial restante (respetando `seed/...`, igual que `StudyProjection`) y registra la nueva revisión. Google Drive propaga los borrados y nuevos eventos al otro dispositivo automáticamente.
  - **Visibilidad en pantalla (PC y celular):**
    - Panel plegable **«Repasado · N»** en Diario y Escenas (`PageReviewsPanel` en `PageScreen.kt`), con chips `✓ bien`, `~ sugerido`, `+ nueva`, `✗ fallo` (fallos primero) tocables para abrir el diccionario.
    - Nuevo orden **`Orden: recientes`** (`lastReviewAt DESC`) en *Estudio › Vocabulario* y *Gramática*.
    - Bloque **«Practicado recientemente»** en *Estudio › Resumen* (`ProgressScreen.kt`), tocable para abrir el detalle del ítem.
- **Opciones descartadas:**
  - *Reemplazar siempre los eventos de la página al re-revisar sin preguntar:* descartado porque re-revisar una página después de corregir los propios errores borraría los fallos reales del primer intento.
- **Cómo cambiarlo en el futuro:**
  - Consultas de eventos y `failedSince`: `Daos.kt` (`MemoryDao`).
  - Recálculo FSRS, `replaceReview` y enlace automático `matchCorrectionItem`: `Repositories.kt` (`StudyRepository`) + pruebas en `ReviewAgainTest.kt`.
  - Panel en página y casilla de reemplazo: `PageViewModel.kt` y `PageScreen.kt`.
  - Orden «Recientes» y bloque «Practicado recientemente»: `StudyScreen.kt` y `ProgressScreen.kt`.

---

## D-13 · Oraciones completas en Workbook → Anki, edición previa y detección de gramática de libro
- **Fecha:** 2026-12-07
- **Contexto:** En ejercicios del workbook de completar un espacio en blanco (texto impreso antes y/o después del hueco), el prompt `workbookReview` pedía transcribir en `"w"` solo lo escrito a mano. Como `WorkbookCards.sentences` usaba `corrected`/`natural`/`written` directamente y `"tr"` venía traducido sobre la oración entera, a Anki llegaba el fragmento cortado con la traducción completa. Además, la IA podía omitir el contexto impreso en respuestas modelo (`"r"`), las gramáticas con notación de libro (`A/V-(으)니까`, `-(으)ㄹ 텐데`, `N만 하다`, `V-ㄴ/는다고 하다`) eran descartadas por `GrammarMatch.find`, las tarjetas de oración eran sensibles al punto final al detectar duplicados en AnkiDroid, y el mensaje de resultado de envío quedaba arriba fuera de vista en páginas largas.
- **Decisión:**
  - **Separar «lo escrito a mano» (`"w"`) de «la oración completa» (`"o"`):**
    - `WorkbookReviewItem.fullSentence` lee el campo `"o"` (la oración coreana completa uniendo el texto impreso alrededor del hueco con la versión buena, y `"tr"` traduce exactamente `"o"`). `finalSentence` prioriza `fullSentence` y cae a `answerSentence` en revisiones anteriores.
    - `"w"` conserva solo lo escrito por el estudiante y `WorkbookPractice.cleanSentences` sigue leyendo `written` para que Kiwi no acredite en FSRS palabras impresas del libro.
    - `WorkbookPractice.drill` practica la oración completa (`finalSentence`) comparando `written` contra `answerSentence` para exigir en voz alta la parte que cambió.
    - `Prompts.workbookHints` exige también oraciones completas en `"r"` (respuestas modelo).
  - **Edición manual previa en Anki (`AnkiSection`):** cada `SentenceRow` no enviada muestra la gramática detectada e incluye **«Editar»** (con **«Restablecer»** si ya se editó) para corregir el coreano o la traducción antes de mandar. Las ediciones se guardan en `session.json` (`WorkbookSession.ankiSentenceEdits`) sin alterar el esquema de Room y también alimentan el contexto de `manualWord`.
  - **Gramáticas de libro, multi-parte, duplicados y aviso visible:** `WorkbookCards.matchesGrammar` consulta primero el diccionario (`grammarFamily`) y solo cae a `grammarCandidates` si el diccionario no tiene esa forma, y `GrammarMatch` restringe el recorte de `다` conjugable a colas verbales/cópula reales (`지다`/`하다`/`되다`/`이다`) para evitar falsos positivos en `-으려다` o `보다`/`마다`; en ejercicios multi-parte (`① … ④`) si la IA solo numera el inciso corregido los demás no heredan el error ni entran al drill; el prompt de diálogos pide solo el turno del estudiante en `"o"`; `sentenceDuplicateCandidates` consulta en `AnkiMiner` variantes con y sin puntuación final; `ReviewBlock` verifica integridad léxica también sobre `fullSentence`; y las acciones de Anki limpian `messageStage = null` para que el aviso de resultado/error salga siempre junto al botón **«Enviar N a Anki»** (con respaldo en `StageFeedback` si AnkiDroid no está instalado o aún carga).
- **Opciones descartadas:**
  - *Pedir a la IA que meta el texto impreso dentro de `"w"`:* descartado porque `cleanSentences` pasaría palabras impresas del libro a Kiwi y falsearía el FSRS del estudiante.
- **Cómo cambiarlo en el futuro:**
  - Modelo, prompts y parser: `Models.kt`, `Prompts.kt`, `Parsers.kt` y `FixedResponses.kt`.
  - Construcción de tarjetas y gramática: `WorkbookCards.kt` y `AnkiMiner.kt`.
  - Persistencia y UI: `WorkbookStore.kt`, `WorkbookViewModel.kt`, `WorkbookAnki.kt` y `WorkbookScreens.kt`.

---

## D-14 · Asignación estricta y corregida de «Tus oraciones» en Estudio y al mandar a Anki
- **Fecha:** 2026-12-07
- **Contexto:** Al abrir una palabra en *Estudio › Vocabulario* (p. ej. `긴장되다` usada como `긴장됐는데` en una página del diario) y mandarla a Anki, aparecían listadas todas las oraciones de la página —incluso oraciones sin esa palabra y sin corregir, como `오늘 발표를 것에요`— y Anki recibía esa primera oración ajena con su audio. La causa fue triple: `TargetHelp.stemIn` solo buscaba la raíz literal (`긴장되`, fallando ante contracciones/irregulares como `긴장됐는데`, `만났어요`, `마셨어요`), `StudyRepository.itemUsage` caía a `matching.ifEmpty { sentences }` sin aplicar las correcciones de la página, y `WorkbookCards.studyWordCard` adjuntaba cualquier oración recibida sin comprobar que contuviera la palabra.
- **Decisión:**
  - **`StudyRepository.itemUsage`:** aplica las correcciones activas de cada página (`Cloze.applyCorrections`, igual que `ownSentence`), verifica cada oración con el diccionario + analizador (`DictionaryCloze.wordBlank` / `WorkbookCards.matchesGrammar`, con respaldo `Cloze.blankIn` / `TargetHelp.stemIn` si no hay diccionario) y **nunca** devuelve oraciones ajenas de la página cuando ninguna coincide.
  - **`TargetHelp.stemIn`:** reconoce conjugaciones contraídas/irregulares vía `Cloze.blankIn(..., ClozeKind.VERB)` manteniendo el filtro contra falsos positivos de raíces de una sílaba (`가다` vs. `가방`).
  - **`WorkbookCards.studyWordCard` y `StudyScreen`:** doble barrera de integridad: `studyWordCard` descarta la oración si no contiene realmente la palabra (dejando `Sentence` vacío en vez de mandar una ajena), `surfaceIn` resalta también conjugaciones contraídas (`긴장됐는데`), y `StudyScreen` pasa el analizador Kiwi y espera `itemUsage` antes de mandar a Anki.
- **Cómo cambiarlo en el futuro:**
  - Selección y corrección de oraciones por ítem: `StudyRepository.itemUsage` (`Repositories.kt`), `Cloze.applyCorrections` (`Cloze.kt`) y `TargetHelp.stemIn` (`TargetHelp.kt`).
  - Guardia de tarjeta y UI: `WorkbookCards.studyWordCard` (`WorkbookCards.kt`) y `WordDetailPane` (`StudyScreen.kt`).

---

## D-15 · Calificación de la producción y selección local por página

**8 de diciembre de 2026**

- Usar bien una palabra o estructura vista en una sugerencia, una escena o el cuaderno cuenta como reconocimiento (`HARD`), incluso cuando la IA omite el identificador del catálogo. Si se incorpora a la lista por ese uso, su origen es «laguna». En las primeras 24 horas este acierto conserva al menos la estabilidad previa. Un fallo sigue recibiendo `AGAIN`.
- Se contrasta el identificador de la IA con la palabra, sus conjugaciones o las variantes gramaticales. Ante una discrepancia, se resuelve la forma escrita o se enlaza la corrección usando los ítems de la página.
- Reemplazar un repaso retira los pendientes de esa página y recalcula la memoria. Se eliminan las altas de diario o laguna que quedaron sin eventos ni memoria de sincronización. Al registrar la lectura corregida, un descubrimiento genuino vuelve a figurar como «+ nueva».
- Aprobar una palabra de «Por revisar» conserva el nivel del catálogo. Una palabra de una página recibe un primer acierto. Las de Importar y Escuchar quedan como importadas y disponibles para su primer uso.
- La primera página local del día de cada tipo puede copiar la selección de Drive o usar la semilla diaria compartida. Las siguientes generan su propia selección. Entran los vencimientos hasta el final del día local y se excluyen los repasos de las últimas 12 horas reales. Para las palabras nunca usadas cuentan las etapas de Anki en vivo y las sincronizadas, conservando la más avanzada.
- La gramática agregada a mano participa en las sugerencias. Las escenas excluyen las formas ya ofrecidas como laguna aunque otra acepción tenga distinto identificador. Fuera del catálogo, solo los niveles escritos de `1급` a `6급` se consideran niveles del estándar.

La implementación está en `Fsrs.kt`, `SuggestionEngine.kt`, `Repositories.kt`, `Daos.kt`, `NewPage.kt` y `PageViewModel.kt`.

---

## D-16 · Voz verbal, verbo base y patrón de partículas en `Maru Korean` v3 y KoreanDiary
- **Fecha:** 2026-12-08
- **Contexto:** Al revisar en Anki verbos causativos/pasivos enviados desde Workbook (como `줄이다 = to reduce`), la traducción sola no indicaba de qué verbo base derivan (`줄다`) ni qué partículas exigen (`N을/를 줄이다` frente a `N이/가 줄다`), generando confusión con pares transitivo/intransitivo y verbos dobles (`보이다`, `들리다`). Además, Maru (`koreanOCR`) usa el campo `Examples` de `Maru Korean` para oraciones extra con audio, por lo que mezclar notas gramaticales ahí habría chocado con las tarjetas de PC.
- **Decisión:**
  - **Contrato compartido `Maru Korean` v3 (`MODEL_VERSION = 3`):** se añade un 14.º campo **`Usage`** al final (`ADDED_FIELDS = ["MeaningEs", "Usage"]`), renderizado solo en los reversos (`{{#Usage}}<div class="usage ko">{{Usage}}</div>{{/Usage}}` debajo de `POS` / `Pronunciation`) con CSS `.usage` claro/oscuro. `POS` queda limpio (`verb`) y `pos::verb` intacto; los causativos y pasivos suman las etiquetas `verb::causative` / `verb::passive`.
  - **Clasificador offline determinista (`VerbUsage.kt`):** extrae desde el 한국어기초사전 ya empacado (`DictDetail.related` `가봐라`/`파생어` + `DictSense.patterns`, sin IA ni migración de Room):
    - Causativos y pasivos directos (~350 pares `가봐라 → 동사/형용사`, incluyendo pasivos con objeto retenido como `빼앗기다`/`긁히다`/`눌리다`),
    - Pasivos productivos `X되다` ← `X하다` solo cuando `X하다` es transitivo con objeto estricto (`준비되다` sí; `긴장되다` queda intransitivo),
    - Pareja derivada en el verbo base (`Intransitivo · N이/가 줄다 · causativo: 줄이다`) y régimen de partículas en verbos normales (`Transitivo · N을/를 끄다`, `Intransitivo · N이/가 꺼지다`),
    - Desambiguación de verbos dobles (`보이다`, `들리다`) por homónimo elegido, significado y pistas de partículas (`을/를`, `에게`) en la oración,
    - Formato bilingüe opcional priorizando español (`(disminuir · to decrease)`) cuando existe `app/src/main/assets/dictionary/verb_en.tsv`.
  - **Migración y visibilidad:** `AnkiConnectClient` (Desktop) actualiza `Maru Korean` v1/v2 → v3 in situ igual que Maru (`modelFieldAdd`, `updateModelTemplates`, `updateModelStyling`); en Android `AnkiMiner` avisa si AnkiDroid sigue en v2 antes de sincronizar desde PC. La nota `Usage` se muestra además en *Diccionario / «Más sobre esto»* (`DictionaryExtras`), *Estudio › Vocabulario* (`WordDetailPane`) y vista previa de *Workbook › Tarjetas para Anki* (`WorkbookAnki`).
  - **Puente hacia Maru (`koreanOCR`):** `tools/export_verb_usage.py` exporta los 10.878 verbos del diccionario offline al TSV de 8 columnas (`build/verb_usage.tsv`) que Maru importa en `nikl.db` con `maru dict verbs`, y `tools/import_verb_en_from_nikl.py` permite extraer opcionalmente `verb_en.tsv` desde el `nikl.db` local de Maru.
- **Cómo cambiarlo en el futuro:**
  - Analizador y formato: `VerbUsage.kt`, `KoreanDictionary.kt` (`verb_en.tsv`) y `VerbUsageTest.kt`.
  - Tarjetas y migración v3: `MaruCards.kt`, `WorkbookCards.kt`, `AnkiConnectClient.kt`, `AnkiMiner.kt`.
  - UI y scripts puente: `DictionaryExtras.kt`, `DictionaryExtrasView.kt`, `StudyScreen.kt`, `WorkbookAnki.kt`, `tools/export_verb_usage.py`, `tools/import_verb_en_from_nikl.py`.

---

## D-17 · Prefijos productivos en Diccionario/Anki, fix de `XPN` en `SentenceLemmas` y autocompletado de 문법
- **Fecha:** 2026-12-11
- **Contexto:** Al encontrar palabras formadas con prefijos productivos como `불안전하다` / `불가능하다` (`불-`, 不) o `헛수고` / `되돌아가다`, se detectaron tres brechas: (1) en `SentenceLemmas.kiwiOnly`, si una palabra con prefijo `XPN` no existía en el `한국어기초사전` (como `불안전하다`), el respaldo descartaba el `XPN` y devolvía el antónimo `안전하다`; (2) el campo `Usage` de `Maru Korean` v3 y la ficha del diccionario/Estudio solo anotaban voz/patrón para verbos, sin descomponer prefijos; y (3) al agregar gramática manualmente desde *Estudio › + Agregar*, no había autocompletado pese a tener ya empacadas 336 gramáticas del catálogo estándar y 1.656 entradas gramaticales (`문법‧표현`, `어미`, `조사`) del `한국어기초사전`.
- **Decisión:**
  - **Conservación de `XPN` (`SentenceAnalyzer.kt`):** `SentenceLemmas.kiwiOnly` antepone cualquier morfema `XPN` precedente al tallo verbal o nominal (`불` + `안전` + `하` + `다` → `불안전하다`), evitando que `lemma` devuelva jamás la raíz positiva opuesta.
  - **Detector offline de prefijos (`WordPrefix.kt`):** cubre 14 prefijos hanja (`불-`/`부-`, `비-`, `무-`, `미-`, `재-`, `과-`, `초-`, `반-`, `신-`, `구-`, `다-`, `저-`, `고-`) validados contra el primer carácter hanja de `origin` y raíz exacta con ≥ 2 hanja (más adjetivos nivel 1 con `불-`/`부-`, como `불편하다`), 7 prefijos nativos (`되-`, `덧-`, `빗-`, `헛-`, `맨-`, `풋-`, `맏-`) excluyendo causativos derivados (`빗기다 ← 빗다`), y soporte para compuestas no listadas (`불안전하다 → 불- (不, no) + 안전하다`). Se muestra en `DictionaryExtras`, `WordDetailPane`, `WorkbookAnki` y el campo `Usage` de `Maru Korean` v3 (en verbos causativos/pasivos manda `VerbUsage`; en verbos normales con prefijo como `되돌아가다` se combinan).
  - **Autocompletado de 문법 (`GrammarSuggest.kt`, `StudyRepository.suggestGrammarDrafts`, `StudyEditorDialogs.kt`):** busca en tiempo real al escribir en *«+ Agregar gramática»* (tolerando `V-`, `A/V-`, `-`, `(으)`) combinando el catálogo estándar (prioritario, con nivel `1급`–`6급`) y el `한국어기초사전` sin duplicados, marcando `ya en tu lista` y rellenando al tocar patrón, nivel, significado en español, variantes y ejemplo cortés (`-요`).
- **Cómo cambiarlo en el futuro:**
  - Prefijos y `XPN`: `WordPrefix.kt`, `SentenceAnalyzer.kt`, `DictionaryExtras.kt`, `WorkbookCards.kt` y `WordPrefixAndGrammarSuggestTest.kt`.
  - Autocompletado de gramática: `GrammarSuggest.kt`, `Repositories.kt` y `StudyEditorDialogs.kt`.

---

## D-18 · Conversación externa (Gemini / ChatGPT / Claude) → Estudio (FSRS) + Anki (Android y Windows)
- **Fecha:** 2026-12-15
- **Contexto:** Además de la conversación por voz integrada con Gemini Live API, el estudiante practica conversación directamente en las apps/web de Gemini, ChatGPT o Claude (con su suscripción, para probar modelos nuevos sin costo de API). Necesitaba un flujo en Android y Windows para: (1) registrar las palabras/gramáticas practicadas y consultadas en Estudio/FSRS sin contaminar el diccionario ni duplicar sesiones, y (2) mandar oraciones difíciles o corregidas (`Maru Korean Sentence` v2) y palabras seleccionables (`Maru Korean` v3) a mazos dedicados de Anki con audio.
- **Decisión:**
  - **JSON estructurado en lugar de plantillas HTML de la IA:** la IA externa devuelve un JSON compacto (`tema`, `duracion_min`, `comentario`, `usados`, `consultadas`, `oraciones`) mediante `ExternalChatPrompts` (`startPrompt` opcional con perfil/nivel/diario de hoy/objetivos FSRS + `summaryPrompt` utilizable con cualquier chat). KoreanDiary valida contra el 한국어기초사전 y el catálogo estándar (`LexicalIntegrity`) y construye localmente las tarjetas `Maru Korean` v3 y `Maru Korean Sentence` v2 (`ConversationCards`, reutilizando `WorkbookCards`, `VerbUsage` y `WordPrefix.combinedUsage` de D-17).
  - **Reglas de Estudio y FSRS (`StudyRepository.applyExternalChat`, alineadas con D-02, D-04, D-06, D-12 y D-15):**
    - `usados` (`ok && !ayuda` → `GOOD`, `ok && ayuda` → `HARD`, `!ok` → `AGAIN`): lo ya existente se califica; lo nuevo validado en diccionario/estándar entra con `source = ItemSource.CONVERSATION` (`"conversacion"`, incluido en `StudyDao.grammarIdsForLevels`); palabras ausentes del diccionario/estándar pasan a «Por revisar» (`PendingWord`); gramática inválida se omite (`ExternalStudyAction.SKIP`).
    - `consultadas` (no entendidas o preguntadas sin llegar a usarlas): si también están en `usados`, prevalece `usados`; si ya existen en Estudio reciben `AGAIN` (`EventKind.ASKED`) para volver pronto; si son nuevas y válidas entran a Estudio sin estado FSRS («sin usar», para que el diario las sugiera); palabras ausentes quedan en «Por revisar».
    - Vista previa editable con casillas antes de aplicar (`previewExternalChat`, validando `itemRef` igual que `resolve()` en D-15) y bloqueo atómico por sesión (`ExternalChatStore.update`, `fsrsApplied = true`) para no contar dos veces ni perder cambios si Estudio y Anki corren en paralelo.
  - **Tarjetas Anki y mazos editables independientes:**
    - Preselección conservadora: oraciones con motivo `no_entendi` o `corregida` vienen marcadas (`natural` desmarcada); palabras `ASKED` vienen marcadas solo si `verified == true` (nunca se premarcan palabras ausentes del diccionario, D-06). Las palabras que ya entraron como `FAILED`/`HELPED` o que solo aparecen en oraciones `natural` conservan su origen sin promoverse a `ASKED`. Las demás palabras practicadas (`PRACTICED`) aparecen en un bloque desplegable para poder mandar cualquiera si el estudiante lo desea.
    - Todas las oraciones permiten edición manual previa (`ankiSentenceEdits`) y contraste léxico (`CorrectionIntegrityNote` + `OfflineWordLookupDialog`), y ninguna palabra recibe una oración ajena que no la contenga (D-14).
    - Mazos dedicados editables en `AppSettings.ankiConvWordDeck` / `ankiConvSentenceDeck` (respaldo: `ankiDeck(words)`), sin sobreescribir los mazos de Workbook/Estudio (`ankiWordDeck` / `ankiSentenceDeck`).
  - **Persistencia sin migración de Room y cobertura de copias:** cada sesión se guarda en `files/conversation/external/<id>.json` (`ExternalChatStore`), subcarpeta dentro de `conversation/` ya respaldada por `BackupFormat.MANAGED_DIRS` y las reglas de backup de Android, sin colisionar con `ConversationStore` ni alterar el esquema de Room (`VERSION = 5`).
  - **Puente Anki en Windows con oraciones y audio:** `AnkiConnectClient` incorpora `storeMediaFile`, `sendSentence`, `ensureMaruSentenceModel`, `existingKeys` por lote con comparación normalizada exacta (evitando falsos positivos por subcadena en Anki) y campos `WordAudio`/`SentenceAudio` en `sendWord`; `DesktopAnkiAudio` sintetiza en lote con Gemini TTS (`ListenApi.speech` + `CardAudio`, cacheado en `cache/anki_audio`), con respaldo a la voz coreana SAPI de Windows (JSON UTF-8 por variable de entorno, salida redirigida a archivo temporal para respetar el timeout) y degradación limpia a tarjeta sin audio. Esto habilita audio también para *Estudio → Mandar a Anki* en Windows.
  - **Alcance explícito:** la exportación a Anki se habilita primero en «Chat externo» (tercera pestaña en *Hablar y escuchar* en Android y botón *Chat externo* en el inicio de Windows); la revisión interna de voz/escucha queda sin cambios por ahora.
- **Cómo cambiarlo en el futuro:**
  - Prompts, modelos, parser y almacén: `ExternalChat.kt`, `ExternalChatStore.kt`.
  - Estudio y tarjetas: `Repositories.kt` (`previewExternalChat`, `applyExternalChat`), `Daos.kt`, `ConversationCards.kt`.
  - Puentes Anki y audio en PC: `AnkiStudyBridge.kt`, `AndroidAnkiBridge.kt`, `AnkiConnectClient.kt`, `DesktopAnkiBridge.kt`, `DesktopAnkiAudio.kt`.
  - UI compartida y navegación: `ExternalChatScreen.kt`, `ConversationScreen.kt`, `DiaryApp.kt`.

---

## D-19 · Endurecimiento de Workbook para uso diario (FSRS con `originPage`, AnkiBridge, multipágina y UX)
- **Fecha:** 2026-12-17
- **Contexto:** Antes de pasar a usar Workbook a diario, una auditoría de punta a punta detectó 12 fallos reales y varios huecos de experiencia: `applyUsage` inundaba `review_events` y Drive con decenas de `SUGGESTED_UNUSED` por página, etiquetaba altas del workbook como `diario`, ignoraba `usage.pending` y congelaba FSRS tras la primera revisión (impidiendo sumar una página 2 o reemplazar una lectura borrosa); `associateBy { it.number }` perdía revisiones ante ejercicios con números repetidos entre bloques/páginas; `WorkbookViewModel` instanciaba su propio `AnkiMiner` saltándose `AndroidAnkiBridge` (desincronizando Estudio); `WorkbookStore` no tenía escritura atómica ni `update()` bajo mutex; `ExifInterface` fallaba en capturas PNG/WebP sin EXIF; `WorkbookCards.words` ignoraba `ankiSentenceEdits` y conservaba `allowSingleFallback = true`; `ProviderId.SHARE` perdía `awaitingPaste` al recrear la pantalla; y la lista de sesiones no mostraba unidad, gramática, puntaje ni Anki.
- **Decisión:**
  - **FSRS del workbook sin migrar Room (`StudyRepository.applyWorkbookUsage`, `originPage = "wb:<sessionId>"`):**
    - Usa `recordUnused = false`, `defaultSource = ItemSource.WORKBOOK`, `preferDictionaryMeaning = true` y etiqueta cada evento con `originPage = "wb:<sessionId>"` (se sincroniza automáticamente vía `StudyProjection` sin cambiar el esquema de Room).
    - Re-revisar sin marcar reemplazo (p. ej. tras agregar la página 2) omite los ítems ya calificados en ese origen y suma solo los nuevos; con la casilla **«Reemplazar el repaso anterior de esta página»** borra los eventos de ese origen, recalcula FSRS, limpia altas espurias de la lectura mala (conservando siempre el vocabulario y gramática impresos del Paso 1) y propaga el reemplazo por Google Drive.
    - El Paso 2 muestra el panel plegable **«REPASADO · N»** (paridad con D-12) e informa palabras en «Por revisar».
  - **Emparejamiento multipágina y tarjetas Anki consistentes:**
    - `WorkbookPractice.matchReviews` empareja ejercicios y revisiones por aparición en orden (con respaldo tolerante a `(1)` ↔ `1`), sin pisar números duplicados, y los prompts piden prefijos únicos cuando hay varios bloques/páginas.
    - `WorkbookViewModel` pasa por `container.anki` (`AndroidAnkiBridge`) para actualizar Estudio al instante y dispara `driveSync.request()` al cambiar `lessons/phone`.
    - `WorkbookCards.words` rechaza oraciones ajenas (`allowSingleFallback = false`, D-14), hereda `ankiSentenceEdits`, soporta edición individual de tarjetas de palabra (`WordEdit` / `ankiWordEdits`) y respaldo offline `dictionary.englishGloss` (`verb_en.tsv`) antes de quedar sin inglés.
  - **Persistencia atómica y UX diaria:**
    - `WorkbookStore.update` + `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`, `ExifInterface` en `runCatching`, limpieza de fotos parciales y `captura.jpg`, rotación 90° (`rotatePhoto`) y reordenamiento (`‹`/`›`) en `PhotoStrip`.
    - `awaitingPaste` persistido en `session.json` + botón «Pegar en caja»; `session.focus` guardado solo al tener respuesta válida de pistas; `addSelectedGrammar` conserva todas las `★` de la página.
    - `WorkbookListScreen` muestra etiqueta opcional, unidad, gramática `★`, puntaje `ok/total`, práctica oral y tarjetas en Anki, con limpieza automática de borradores vacíos al volver atrás. En sesión: botón de 1 toque `Detectar en la página`, filtro «Por corregir / mejorar», `SpeakButton` (TTS) en ejemplos/respuestas/correcciones, `CorrectionIntegrityNote` y selección masiva en `AnkiSection`, y `+ Agregar a tarjetas de Anki` directo desde `LookupDialog` con aviso flotante visible.
  - **Revisión directa sin paso previo de pistas (`WorkbookStage.DIRECT`):** para unidades o páginas ya contestadas a mano en papel, el botón **«Ya la resolví: revisar directo»** ejecuta `Prompts.workbookDirectReview` + `WorkbookParser.parseDirectReview` en 1 sola llamada de visión (revisa respuestas, extrae vocabulario/gramática impresos y unidad, califica FSRS tratando solo lo impreso como visto/sugerido y el resto como recuerdo libre `GOOD`, habilita `REPASADO · N`, reemplazo FSRS, práctica en voz alta y tarjetas Anki, y oculta el bloque redundante de fotos del Paso 2).
- **Cómo cambiarlo en el futuro:**
  - FSRS por origen y DAOs: `Daos.kt` (`MemoryDao`), `Repositories.kt` (`applyWorkbookUsage`, `observeWorkbookReviews`).
  - Emparejamiento y tarjetas: `WorkbookPractice.kt` (`matchReviews`), `WorkbookCards.kt` (`WordEdit`), `Prompts.kt`.
  - Almacén y UI Android: `WorkbookStore.kt`, `WorkbookViewModel.kt`, `WorkbookScreens.kt`, `WorkbookAnki.kt`, `WorkbookLookupUi.kt`.
  - Pruebas de regresión: `WorkbookAuditFixesTest.kt` y `WorkbookStoreTest.kt`.

---

## D-20 · Qué cuenta en el repaso, de dónde sale el tipo de una palabra y qué no se pierde al salir
- **Fecha:** 2026-12-22
- **Contexto:** Una revisión del código encontró nueve errores que Jorge aprobó arreglar, con pruebas en el emulador y en la PC, sin publicar y **sin tocar su base de estudio**. Unos calificaban mal el repaso (la IA nombra dos veces el mismo ítem, un chat externo registrado dos veces, el reemplazo olvidado tras un pegado fallido). Otros guardaban datos equivocados (adverbios de Anki como verbos, palabras a mano como sustantivos, oraciones ajenas en palabras de una sílaba). Otros perdían trabajo (salir del workbook con la IA leyendo, girar el celular, tocar fuera de un cuadro).
- **Decisión:**
  - **Un ítem, una calificación por revisión:** `registerUsage` junta todo lo que la IA dijo de cada ítem antes de calificar: un fallo en cualquiera de sus usos es fallo; si no, con ayuda es «difícil». Antes valía el primero y un error podía contar como acierto. `CorrectionParser.mergeUsed` hace lo mismo al leer la respuesta, y los prompts del workbook piden cada cosa una sola vez.
  - **Tipo de una palabra:** al agregarla a mano, sale del estándar o del diccionario mientras no elijas otro. De Anki, «adverb» se mira antes que «verb».
  - **Oraciones de una palabra (amplía D-14):** una palabra del diccionario se busca con sus partículas, conjugada o en el verbo que sale de ella (`DictionaryCloze.mention`), nunca dentro de otra: 일 no está en 내일 ni 물 en 선물. Una de una sílaba, sin diccionario, solo cuenta entera (`NounParticles`).
  - **Cada chat externo cuenta una vez (amplía D-18):** sus eventos llevan `originPage = "xc:<id>"`; si ya hay alguno, no se vuelve a calificar. La marca `fsrsApplied` de su archivo sola no bastaba: se guarda aparte de la base, y la app podía cerrarse entre una cosa y la otra.
  - **Revisión con un chat (amplía D-12):** que falta pegar la respuesta, y si reemplaza el repaso anterior, se recuerda hasta que se aplica (`PageViewModel.sharedReview`), aunque salgas de la página o Android cierre la app mientras estás en el chat.
  - **Lo que el workbook le pide a la IA sigue aunque salgas** (`WorkbookViewModel.launchRequest`, en el alcance de la app), como la revisión del diario.
  - **Lo escrito no se pierde al girar el celular** en «¿Esto es lo que escribiste?», «Pega la respuesta del chat», «¿Cómo digo?», el repaso rápido e «Importar». Los dos cuadros de la página y «Teclado» (PC) tampoco se cierran con un toque fuera; los de editar tarjetas, palabras y mazos, todavía sí. «Importar» lo guarda en un `ViewModel` y no en el estado de la pantalla, porque una lista larga pasa del tope de Android (~1 MB).
  - **Lo ya guardado no se corrige solo:** las palabras que entraron con el tipo equivocado siguen igual, porque corregirlas en bloque cambiaría la base de estudio. Una por una, con «Editar».
- **Cómo cambiarlo en el futuro:**
  - Calificación y origen: `Repositories.kt` (`registerUsage`, `applyExternalChat`, `addManualWord`), `Parsers.kt` (`mergeUsed`), `AnkiStatus.kt` (`mapPos`).
  - Oraciones: `DictionaryCloze.kt` (`mention`), `NounParticles.kt`, `WorkbookCards.kt` (`mentions`), `TargetHelp.kt` (`stemIn`).
  - Pantallas: `PageViewModel.kt`, `PageScreen.kt`, `WorkbookViewModel.kt`, `ImportScreen.kt`, `StudyEditorDialogs.kt`, `ExternalChatScreen.kt`.
  - Pruebas: `WordInSentenceTest.kt`, `StudyAnkiFeatureTest.kt`, `ExternalChatTest.kt`, `WorkbookAuditFixesTest.kt`; en el emulador, `EmulatorFlowsTest.kt` (cómo correrlas: `docs/PRUEBAS.md`); en la PC, `DesktopAuditFixesTest.kt`.

## D-21 · En qué orden recibe los trazos el reconocedor de letra
- **Fecha:** 2026-12-23
- **Contexto:** «Revisar» leía mal letra clara: 자구 por 자꾸, 없었어요 por 입었어요, 많이어요 por 많이 났어요. Los reconocedores (ML Kit y Windows Ink) dependen del orden de los trazos, y desde el 2026-11-05 la app los ordenaba de izquierda a derecha en cada renglón, para que una palabra borrada y reescrita volviera a su lugar. Esa regla desarmaba sílabas escritas normalmente: en 꾸, 났, 었 o 많 el 받침 o la vocal empiezan más a la izquierda que la primera consonante. La PC tenía la misma regla copiada, así que parte de la mala lectura que motivó D-10 venía de aquí y no de Windows Ink.
- **Decisión:**
  - **Lo escrito de corrido no se reordena.** Los trazos van en el orden en que se escribieron.
  - **Solo se mueve lo reescrito, y entero.** Un tramo es una reescritura si la pluma vuelve atrás más de 0,8 renglones, si tras una pausa de más de 0,7 s escribe a la izquierda de algo que se lee después, o si salta por encima de lo que ya estaba. Ese tramo va donde menos trazos quedan del lado equivocado. Un 받침 bajo su vocal no es una reescritura, aunque se piense mucho antes de escribirlo.
  - **La misma regla en el celular y en la PC** (Kotlin y Rust): se cambian juntas.
- **Medido** con cuatro renglones copiados de capturas reales: ML Kit fallaba en las mismas sílabas que en el celular y ahora lee todas bien, también con cada sílaba borrada y reescrita (33 de 33). Windows Ink pasó de «모많이 있어요» y «옷을 요있어요» a «많이 났어요» y «옷을입었어요». Lo que queda son espacios.
- **Opciones descartadas:**
  - *Quitar el orden y mandar siempre los trazos como se escribieron:* una palabra reescrita en medio se leería al final del renglón.
  - *Leer siempre la imagen con IA:* gasta cuota y necesita red (D-10); el problema no era el reconocedor.
- **Cómo cambiarlo en el futuro:** `InkOrdering` en `shared/src/commonMain/kotlin/com/jorge/koreandiary/ink/Ink.kt` y `orden_espacial` en `desktop/prueba-reconocedor/src/tinta.rs`; pruebas en `InkOrderingTest.kt` y en el mismo `tinta.rs`.

---

## D-22 · Qué significado lleva una tarjeta, de qué perfil de Anki es tu lista y qué audio se acepta
- **Fecha:** 2026-12-24
- **Contexto:** Una revisión de lo que KoreanDiary lee de Anki y le manda encontró 21 puntos, y Jorge pidió empezar por seis: (1) abrir Anki en otro perfil cambiaba la lista de Anki y la subía a Drive sin avisar; (2) «Traer» podía importar lo leído antes de ese cambio; (3) una palabra con varios significados llevaba siempre el primero (문장 «escritor», 눈 «ojo»); (4) un adjetivo de tu lista salía como verbo (크다 «crecer»); (5) en las tarjetas de oración, 수 de «할 수 있다» era «número» y, sin el analizador, 타고 era «arder» e 이 «diente»; (6) el audio de un solo texto no se revisaba y podía quedar en silencio.
- **Decisión:**
  - **Qué palabra es cuando varias se escriben igual (`WordSense`):** deciden, en este orden, el significado que ya se sabe (el que dio la IA para esa oración, o el de tu lista), el tipo y, en un verbo, el objeto de la oración («비행기를 타고» no puede ser «arder»). Si nada decide, la más común, como antes. El texto sigue saliendo del diccionario (D-06): lo de la IA solo elige entre sus significados. La palabra elegida decide también el inglés de reserva, la pronunciación y la línea de uso.
  - **En las palabras de Estudio manda el tipo guardado.** Un significado que la app llenó con el de otra palabra (싸다 adjetivo con «envolver») no va a la tarjeta; lo que escribiste tú, sí. Lo guardado no se corrige (D-20).
  - **La oración dice lo mismo que sus palabras:** las que ya se explicaron en la página o en el chat llevan ahí ese significado, sin cambiarles la categoría que leyó el analizador.
  - **Sin el analizador**, una tabla corta (`SentenceBreakdown.USUAL`) lee bien las palabras más comunes que se confundían, y la pantalla de las tarjetas avisa que falta descargarlo. «Chat externo» lo carga si hay Anki; el diario sigue sin cargarlo (D-07).
  - **Tu perfil de Anki (PC, amplía D-03):** la app recuerda de qué perfil salió la lista. Con otro perfil abierto tienen que estar 9 de cada 10 palabras (lo renombraste); con el mismo, la mitad (pudiste borrar un mazo). Si no, no guarda, no sube nada a Drive y lo dice; «Usar lo que hay en Anki» lo acepta. Tampoco manda tarjetas a otro perfil.
  - **«Traer»** importa lo que hay en Anki en ese momento. Lo leído antes vale solo si Anki está cerrado.
  - **Audio:** también el de un solo texto tiene que sonar y durar lo razonable; si no, va la voz del sistema o la tarjeta sin audio, y lo dice. Uno en silencio guardado antes se vuelve a grabar.
- **Medido el 2026-12-24:** de las 350 palabras de Estudio cambian 13 tarjetas. En las oraciones del diccionario, sin el analizador, el significado coincide con el que da con él en 88 de cada 100 palabras (antes 84). En las frases del diccionario donde el objeto cambia el verbo, acierta 286 de 346 (antes, 1).
- **Opciones descartadas:**
  - *Elegir por parecido con las frases de ejemplo del diccionario:* acierta menos que la más común.
  - *Elegir por nivel, o preferir siempre el adverbio:* un punto más de acierto a cambio de equivocar palabras que hoy salen bien.
  - *Rechazar cualquier perfil con otro nombre:* un perfil renombrado dejaría de funcionar.
  - *Guardar el perfil en `anki-status.json`:* es lo que viaja al celular (`anki/status`) y su formato no se toca; va en `anki-perfil.json`, solo en la PC.
- **Cómo cambiarlo en el futuro:**
  - Significado: `WordSense.kt`, `SentenceBreakdown.kt`, `WorkbookCards.kt`, `ConversationCards.kt`, `Repositories.kt` (`dictionaryMeaning`); pruebas en `WordSenseTest.kt`, `SentenceBreakdownTest.kt` y `AnkiCardsTest.kt`.
  - Perfil y «Traer»: `DesktopAnkiBridge.kt` (`sameCollection`, `wrongProfile`), `AnkiStudyBridge.kt` (`toImport`), `StudyScreen.kt`, `StudyAnkiPanel.kt`; pruebas en `AnkiProfileTest.kt`.
  - Audio: `CardAudio.kt` (`plausible`, `usable`), `DesktopAnkiAudio.kt`, `AnkiMiner.kt`; pruebas en `AnkiCardsTest.kt` y `AnkiConnectClientTest.kt`.

---

## D-23 · El significado sigue a la oración, y el que no está en el diccionario se marca
- **Fecha:** 2026-12-24
- **Contexto:** Jorge preguntó qué pasa con 지키다, que es «respetar» en 교통 규칙을 지켜요 y «proteger» en 나라를 지켜요. Con D-22 lo que decía la IA ya elegía entre los significados del diccionario, pero quedaban dos fallas: con una página entera la IA suele dar varios («té, carro» en 차가 식기 전에 드세요) y ganaba el que más palabras compartía; y si el diccionario no tenía el de esa oración (정 en 약을 두 정 먹었어요, «pastillas»), iba otro sin avisar.
- **Decisión:**
  - **Se le pide a la IA qué significa cada palabra en esa oración**, con sinónimos (`Prompts.MEANING_THERE`): en las pistas, la revisión directa, el chat externo y la palabra que agregas a mano. Manda lo primero que dijo; lo demás desempata.
  - **El texto sigue saliendo del diccionario** (D-06). Solo si ninguno de sus significados es el que dijo la IA va el de la IA, en rojo, «según la IA», para revisarlo antes de enviarlo. Cambia D-22, que nunca escribía lo de la IA.
  - **Eso vale solo en una tarjeta con su oración** (workbook y chat externo). En la lista de Estudio nunca entra lo de la IA si el diccionario tiene la palabra.
  - **Una palabra con un solo significado** en el diccionario lleva siempre ese, sin aviso: lo que dijo la IA es un sinónimo. *(Cambiado por D-30: si la IA dijo otra cosa, va lo suyo, en rojo.)*
  - **«Editar» una palabra del workbook** cambia también el significado en español. Lo que escribes tú manda, también dentro de las tarjetas de oración.
- **Medido el 2026-12-24** con 140 oraciones del diccionario de palabras con varios significados: bien o marcadas, 133 (antes, 79 de cada 100). Lo respondió Gemma 4 12B, no Gemini, que es la que usa la app, y sin fotos de páginas reales. De 140 palabras con un solo significado, en 128 la IA dijo lo mismo y en 12, un sinónimo.
- **Opciones descartadas:**
  - *Escribir siempre lo de la IA:* sus errores pasarían sin aviso y la misma palabra saldría distinta cada vez.
  - *Escribir siempre el más parecido del diccionario:* es lo que hacía D-22, y escribía otro significado sin decirlo.
  - *Decirle en el prompt lo que no debe hacer* («nunca «té, carro»»): lo repetía.
- **Cómo cambiarlo en el futuro:** `WordSense.kt` (`there`), `Prompts.kt` (`MEANING_THERE`, `wordMeaning`), `WorkbookCards.kt`, `ConversationCards.kt`, `WorkbookAnki.kt`, `ExternalChatScreen.kt`, `Repositories.kt` (`dictionaryMeaning`); pruebas en `WordSenseTest.kt`, `AnkiCardsTest.kt`, `ExternalChatTest.kt` y `WorkbookPracticeTest.kt`.

---

## D-24 · Una palabra con varios significados, y dos que solo se escriben igual
- **Fecha:** 2026-12-24
- **Contexto:** Si 지키다 estaba en Anki como «respetar», en una página donde es «proteger» salía «ya en Anki» y ese significado se perdía. Y 배 «barriga» no dejaba mandar 배 «barco», que es otra palabra.
- **Decisión:**
  - **Dos botones** en la palabra que Anki ya tiene con otro significado, en el workbook y en el chat externo: «Agregar a mi tarjeta» y «Hacer otra tarjeta». Primero va el que corresponde. Nada se hace solo, como en D-03: las tarjetas que tienes no cambian si no los pulsas.
  - **«Agregar a mi tarjeta»** suma el significado al final de `Examples`, con su oración y su audio. El resto de la tarjeta y sus repasos quedan igual.
  - **«Hacer otra tarjeta»** es para dos palabras que solo se escriben igual. Todas las de esa palabra muestran entonces su oración por delante, porque las letras no dicen cuál es. Sin oración no se ofrece.
  - **Qué es lo mismo:** dos significados que comparten una palabra en español o, si a uno le falta, en inglés. Si uno está solo en español y el otro solo en inglés no se sabe, y no se dice nada.
  - **Que son dos palabras lo dice el diccionario.** Ante la duda, es la misma, salvo que tenga un solo significado: 배 «barco» no puede tener otro. Un sustantivo que también es adverbio (진짜) es una sola.
  - **Sin agregar un campo al tipo de nota.** Obligaría a Anki a elegir qué lado de la sincronización se queda, y se podrían perder repasos del celular. La oración de delante va en `WordAudio`, antes del sonido.
  - **Es el mismo HTML y la misma regla que en Maru** (`crates/maru-srs/src/anki_meanings.rs` y `mine-core.js`): se cambian juntos.
  - **Límites:** solo tarjetas «Maru Korean» de tus mazos. Las de Evita, y las que el celular conoce solo por la foto de la PC, siguen «ya en Anki». Estudio no tiene los botones. Con otro perfil abierto no se lee ni se escribe (D-22).
- **Comprobado el 2026-12-24** en un Anki de escritorio aparte y en el AnkiDroid del emulador: el resto de la tarjeta queda igual, Anki no pide subir todo a AnkiWeb, repetir el botón no duplica nada, y cada programa lee lo que escribió el otro.
- **Opciones descartadas:**
  - *Una tarjeta por significado:* 지키다 saldría varias veces con la misma cara y otra respuesta.
  - *Un campo nuevo para la oración de delante:* por la sincronización.
- **Cómo cambiarlo en el futuro:** `CardMeanings.kt`, `AnkiCaseActions.kt`, `AnkiStudyBridge.kt` (`casesOf`), `AnkiConnectClient.kt`, `DesktopAnkiBridge.kt`, `AnkiDroid.kt` (`update`), `AnkiMiner.kt`; pruebas en `CardMeaningsTest.kt` y `AnkiMeaningsTest.kt`.

---

## D-25 · «Mandar a Anki» usa la oración de tu libro
- **Fecha:** 2026-12-24
- **Contexto:** Una palabra que entró a Estudio desde el workbook iba a Anki con una oración del diario o sin ninguna, y sin inglés, aunque su página guardada tiene las tres cosas. La misma palabra salía mejor mandada desde la página.
- **Decisión:**
  - **En el celular**, una palabra con fuente `workbook` lleva la oración, la traducción y el inglés de la página más nueva donde significa lo que dice tu lista. El mensaje lo cuenta. No se pide nada a la IA.
  - **Una oración nunca va con el significado de otra.** Si el de tu lista lo puso la app sin saber cuál era (el más común, `WordSense.filledByDefault`), va el de la página y el mensaje lo dice. Si lo corregiste en la página, va tu corrección. Si ninguna página coincide, la tarjeta es la de antes.
  - **Un significado que dio solo la IA** (D-23) no sale desde Estudio, donde no se puede revisar.
  - **En la PC no cambia nada:** las páginas del workbook están solo en el celular.
- **Cómo cambiarlo en el futuro:** `BookCards.kt`, `WorkbookStore.kt` (`savedPage`, `mayHave`), `AndroidAnkiBridge.kt` (`bookCard`); pruebas en `BookCardsTest.kt` y `WorkbookStoreTest.kt`.

---

## D-26 · La gramática nueva que no está en el diccionario se marca, sin frenarla
- **Fecha:** 2026-12-24
- **Contexto:** Jorge preguntó si algo impide agregar por accidente una palabra que no existe. Las palabras nuevas ya pasan por el diccionario y, si no están, van a «Por revisar». La gramática no: la que trae la IA (página del libro, chat externo, revisión del diario) entraba a la lista sin avisar, aunque estuviera mal leída (-느라구 por -느라고).
- **Decisión:**
  - **Se marca, no se frena.** Una gramática que no está en el diccionario ni en el estándar dice «No en dicc.» en Estudio › Gramática (con el filtro «Sin diccionario»), en el chat externo, en «Gramática de la página» y en «Repasado». Entra igual que antes y nada cambia de casilla, tampoco la ★. Si se parece a una del diccionario, Estudio dice cuál.
  - **Se comprueba por partes** (`GrammarPieces`). Los libros escriben la gramática de muchas maneras (A-다고 하다, V-ㄴ/는다고 하다; 아무리 A/V-아도/어도), y el diccionario no la tiene entera. Se separan las formas y las partes de cada una, y todas tienen que estar.
  - **Un solo verificador (amplía D-06).** Es el mismo del cuadro «+ Agregar gramática», que deja de pedir «Guardar de todos modos» con formas de libro correctas.
  - **Sin ruido (D-07):** ante una forma rara pero bien armada, no dice nada. Prefiere callar un error a marcar una correcta.
- **Medido el 2026-12-24:** con el verificador de antes salían marcadas 54 de las 218 gramáticas de la lista de Jorge, todas correctas; ahora, ninguna. De 238 escritas como en los libros, 1 (antes, 91). De 30 con un error típico, marca 29 y en 23 dice cuál era. De 1033 con una letra cambiada al azar, marca 844: las otras 189 pasan sin aviso.
- **Opciones descartadas:**
  - *Mandarla a «Por revisar», como las palabras:* una gramática rara pero correcta de tu libro no entraría sola a la lista.
  - *Desmarcar su casilla:* la ★ sale marcada porque es la que estás estudiando.
  - *Comparar parte por parte con las parecidas:* daba falsas alarmas (의해서 y 위해서 existen las dos).
- **Cómo cambiarlo en el futuro:** `GrammarPieces.kt`, `LexicalIntegrity.kt` (`isKnownGrammar`, `checkGrammar`), `Repositories.kt` (`unverifiedGrammar`, `previewExternalChat`), `CorrectionIntegrity.kt` (`UnverifiedBadge`), `StudyScreen.kt`, `ExternalChatScreen.kt`, `PageScreen.kt`, `WorkbookScreens.kt`; pruebas en `GrammarPiecesTest.kt` y `DesktopAuditFixesTest.kt`.

---

## D-27 · Una tarjeta rechazada no detiene a las demás, el chat externo mira lo que tienes en la PC y el nivel de Maru se entiende
- **Fecha:** 2026-12-25
- **Contexto:** De los 21 puntos de la revisión de Anki, Jorge aprobó tres más. En la PC, si Anki rechazaba la segunda de 5 tarjetas, las 3 siguientes no entraban. En el celular, el chat externo solo miraba AnkiDroid y mandaba palabras que ya estaban en la PC (가수, 저녁); el workbook sí las reconocía. Y Maru empezó a escribir el nivel en inglés («TOPIK 1», «Beginner»), que aquí entraba tal cual.
- **Decisión:**
  - **Envío desde la PC:** si Anki rechaza una tarjeta, siguen las demás. El mensaje dice cuáles no entraron y por qué, y quedan marcadas. Solo se detiene si Anki se cierra o deja de contestar, porque las siguientes tampoco entrarían.
  - **«Ya en Anki» en el celular (amplía D-06 y D-18):** cuenta lo de AnkiDroid y la foto de la PC, también en el chat externo. **Límites:** la foto no guarda oraciones, y dice lo que había en tu último «Actualizar Anki» sincronizado.
  - **Nivel de una tarjeta de Maru:** «TOPIK 1» es `1급` y «Beginner», `초급`. El del diccionario (`초급`, `중급`, `고급`) cede ante el del estándar, que es más preciso; un `1급`–`6급` de la tarjeta manda, como antes.
- **Comprobado el 2026-12-25** en un Anki de escritorio aparte (una tarjeta rechazada, y Anki cerrado a la mitad) y en el emulador con AnkiDroid. En las tarjetas de Jorge todavía no había ningún nivel en inglés.
- **Cómo cambiarlo en el futuro:** `DesktopAnkiBridge.kt` (`sendBatch`, `ankiGone`, `refusedNote`), `AndroidAnkiBridge.kt` (`existingKeys`), `AnkiStatus.kt` (`keysOf`, `mapLevel`), `Repositories.kt` (`importFromAnki`); pruebas en `AnkiConnectClientTest.kt` y `StudyAnkiFeatureTest.kt`.

---

## D-28 · Lo que traes de Anki lleva los dos idiomas, y los envíos no se cortan ni repiten
- **Fecha:** 2026-12-25
- **Contexto:** Jorge aprobó ocho puntos más de la revisión de Anki. Más de 40 de las 82 palabras que trajo de Evita quedaron solo en inglés. Salir de la pantalla cortaba el envío a la mitad. 50 tarjetas sin sonido tardaban 19 s en la PC, y Estudio bajaba las 9082 tarjetas de Evita en cada lectura. Una palabra con negrita o con un espacio de más en Anki no se reconocía y podía repetirse. Un mazo escrito con otras mayúsculas o con `::` al final hacía fallar el envío. Los errores salían en inglés, y Estudio creaba los tipos de nota de Maru en AnkiDroid sin preguntar.
- **Decisión:**
  - **Los dos idiomas al «Traer de Anki»** (Jorge: «me ayuda más a definir el significado»): «hermano menor [younger sibling]», en el mismo campo de siempre, sin tocar Room ni lo que viaja por Drive. El español es el de la tarjeta; si solo hay inglés, el del diccionario **que dice lo mismo que ese inglés**. Si no se sabe cuál es, queda solo el inglés: mejor eso que un español de otro sentido. Lo que compara con el diccionario usa solo el español, y al mandar cada idioma va a su campo.
  - **Lo que ya está en Estudio no cambia** (D-20): no se completa en bloque sin que Jorge lo pida.
  - **Los envíos siguen aunque salgas** (como los pedidos a la IA, D-20), en el celular y en la PC, y van de a uno. Al volver, la pantalla dice en qué van o cómo terminaron. Cerrar la app sí los corta.
  - **«Ya en Anki» mira lo que se ve en la tarjeta,** sin formato ni espacios, y en la PC también el mazo de destino aunque no esté en `Coreano`, y las que estén en un mazo filtrado. Las nuevas de Evita siguen sin bloquear (D-02).
  - **Un envío se prepara una vez** y solo si queda algo que agregar: ya no deja mazos vacíos. Se comprueba de nuevo después del audio, que tarda.
  - **El nombre de un mazo se limpia** (espacios, `::` de más), y si Anki ya lo tiene con otras mayúsculas, va a ese.
  - **Los mensajes dicen qué hacer,** en español: Anki cerrado, abierto pero ocupado, sin colección abierta. Lo que no se conoce sale como «Anki dijo: …».
  - **Estudio pregunta antes de crear los tipos de Maru,** con el mismo cuadro del workbook: crearlos en el celular cuando ya existen en la PC deja dos con el mismo nombre al sincronizar.
- **Medido el 2026-12-25** en un Anki de escritorio aparte: 50 tarjetas sin sonido, 4,4 s (antes, 19); repetirlas, 0,5 s. La búsqueda de los mazos propios en el Anki de Jorge, sin escribir: 0,4 s en vez de 5,7, con las mismas 108 tarjetas; la lectura entera, con Evita, 1,4 s en una copia (antes, 6,5). De las 80 palabras de Evita de Jorge, 4 quedan solo en inglés (제, 누구, 이거, 안녕하다); de las 6500 del mazo, 556. En el emulador con AnkiDroid se cerró la pantalla a mitad del envío y las 12 tarjetas llegaron.
- **Opciones descartadas:**
  - *Un campo nuevo para el inglés:* cambia la base y la sincronización.
  - *Buscar el español con una comparación más floja:* completaba 158 palabras más del mazo de Evita, pero algunas con otro sentido.
- **Límite:** el español es el del diccionario, y en algunas palabras comunes es raro (만나다 «confluirse»).
- **Cómo cambiarlo en el futuro:** `BothMeanings.kt`, `WordSense.kt` (`inSpanish`), `senses_en.tsv` (lo crea `tools/import_senses_en_from_nikl.py`), `Repositories.kt` (`importFromAnki`), `AnkiSends.kt`, `AnkiProblems.kt`, `AnkiStatus.kt` (`cleanDeck`, `deckIn`), `AnkiConnectClient.kt` (`fieldIs`, `prepareWords`), `DesktopAnkiBridge.kt`, `AnkiDroid.kt`, `AnkiMiner.kt`, `AndroidAnkiBridge.kt`, `StudyAnkiPanel.kt` (`MissingAnkiTypesDialog`); pruebas en `BothMeaningsTest.kt`, `AnkiSendsTest.kt`, `AnkiBatchTest.kt`, `AnkiConnectClientTest.kt` y `AnkiMeaningsTest.kt`.

## D-29 · El nivel del sustantivo en la tarjeta, y el español de lo que ya estaba
- **Fecha:** 2026-12-25
- **Contexto:** los últimos puntos de la revisión de Anki. 60 de las 350 palabras de Estudio salían a Anki sin nivel, y la mitad eran verbos como 이용하다, que ni el estándar ni el diccionario clasifican aunque sí tengan 이용. 환경 오염 resaltaba solo 환경, un significado se cortaba a media palabra y 부지런하다 llevaba de oración «부지런하다.». Una tarjeta de cualquier tipo en los mazos de Jorge entraba con su primer campo, aunque fuera una oración. Y si Maru o esta app pasaba a una versión nueva del tipo de nota, la otra la devolvía a la suya. Jorge pidió las palabras en los dos idiomas (D-28) y aprobó completar las que ya tenía.
- **Decisión:**
  - **Un verbo o adjetivo con 하다 o 되다 sin nivel propio lleva el de su sustantivo, solo en la tarjeta** (Jorge: sí). En Estudio sigue «desconocido»: ahí el nivel decide qué se sugiere (D-15). El orden es: el que ya tiene, el estándar, el diccionario, su sustantivo. El sustantivo es el que enlaza el diccionario, con su número: 감사하다 «agradecer» es 1급 por 感謝, no 5급 por 監査 «auditoría». Si ese no tiene nivel, la tarjeta va sin nivel.
  - **Es una aproximación:** en 71 parejas que el estándar tiene completas, 11 coinciden y 40 difieren en un nivel como mucho. Maru hace casi lo mismo desde el 2026-12-23: mira el sustantivo que se escribe igual, no el enlazado.
  - **Una expresión se resalta entera,** si las palabras que siguen empiezan como las suyas (마음에 들다 → «마음에 들어요»); si no, solo la primera, como antes.
  - **Una oración de una sola palabra no va en la tarjeta:** se busca otra y, si no hay, va sin oración (como en D-14). La que Jorge escribe a mano se respeta.
  - **Un significado largo termina en una palabra entera.** Lo guardado con el corte de antes no cambia en Estudio, se sigue reconociendo como «lo que puso la app» y sale bien en la tarjeta.
  - **De Anki se leen solo los tipos de D-02,** también con lo que Anki les agrega al nombre cuando hay dos iguales («Maru Korean-1a2b3»).
  - **El diseño de un tipo de nota solo se actualiza si el de Anki es de una versión menor,** en esta app y en Maru.
  - **«Agregar el español a N»** en «Resumen»: muestra las palabras que tienen solo el inglés de su tarjeta y cómo quedarían; Jorge elige y aprieta. Nada cambia sin eso (D-20). Cuenta solo las que dicen lo mismo, letra por letra, que el inglés de su tarjeta: no se adivina en qué idioma está un texto, ni se toca lo que él escribió.
- **Medido el 2026-12-25** con una copia de su Estudio y su Anki, sin escribir: de las 350 tarjetas cambian 29 niveles (de 60 sin nivel quedan 31), un significado cortado y una oración de una palabra; nada más. El español se puede agregar a 40 palabras. Con un Anki aparte, las versiones 4 y 30 quedan como están y una anterior se actualiza.
- **Opciones descartadas:**
  - *Guardar ese nivel en Estudio:* el diario sugeriría palabras por un nivel que no es el suyo.
  - *Usar el sustantivo que se escribe igual, sin mirar el enlace:* da un nivel ajeno en un centenar de verbos (가설하다 «instalar», por 가설 «hipótesis»).
  - *Completar el español al actualizar:* cambia lo guardado sin que Jorge lo vea.
- **Límite:** en el celular, «Agregar el español» solo ve los mazos propios; las de Evita se completan en la PC y llegan por Drive.
- **Cómo cambiarlo en el futuro:** `CardLevel.kt`, `StandardCatalog.kt` (`levels`), `WorkbookCards.kt` (`tokenAt`, `hasContext`), `ConversationCards.kt`, `WordSense.kt` (`studyMeaning`, `whole`), `AnkiStatus.kt` (`wordField`), `MaruCards.kt` (`layoutVersion`), `AnkiConnectClient.kt`, `Repositories.kt` (`missingSpanish`, `addSpanish`), `StudySpanishDialog.kt`, `StudyScreen.kt`; en Maru, `anki.rs` (`layout_version`) y `anki_sentence.rs`. Pruebas en `CardDetailsTest.kt` y `AnkiNoteTypesTest.kt`.

---

## D-30 · Gemini sin modelos Flash, pensando mucho, y la palabra de la IA cuando el diccionario no la tiene
- **Fecha:** 2026-12-25
- **Contexto:** Jorge pidió dejar los modelos Flash («mínimo Hydrogen tenemos que estar usando, o Helium») y que todo piense mucho por defecto, el significado de una palabra también, pero que se pueda cambiar. Al medirlo salieron seis tarjetas con otro significado que el de su oración: 덮이다 «cubrirse» en un libro cerrado, 읽히다 «hacer leer» en «este libro se lee mucho», 긁히다 «rascarse» en una tarjeta que no pasa, 사실 «realidad» por «de hecho», 돌 «primer cumpleaños» en 세 돌, y 부모님 con su definición.
- **Decisión:**
  - **Modelos por defecto:** `gemini-helium` para corregir, «¿Cómo digo?», las sugerencias, la conversación y el guion de Escuchar; `gemini-4-hydrogen` para explicar, el significado de una palabra y las fotos del workbook. Siguen iguales los de voz (`gemini-3.8-live` y `gemini-3.8-flash-tts`), que son de audio.
  - **Lo guardado:** Ajustes guarda todos los campos aunque no los toques. Al abrir esta versión por primera vez, un Flash que era el de por defecto se cambia por el nuevo, una sola vez. Un modelo que Jorge eligió no se toca, y si después escribe un Flash, se queda.
  - **Cuánto piensa Gemini: «Mucho» por defecto,** en tres partes que se cambian en Ajustes › IA: corregir, explicar, leer fotos y el guion; el significado de una palabra (solo en el celular, donde está el workbook); y «¿Cómo digo?», «Actualizar» y la ayuda al conversar. Si el modelo no admite el nivel, se repite el pedido sin él.
  - **Una revisión espera 4 minutos** (antes 2): pensando mucho, una página corta del diario tardó 68 segundos. Lo rápido sigue en 2.
  - **Qué significado lleva la tarjeta (amplía D-23):**
    - Una palabra con un solo significado lleva el de la IA, en rojo, si la IA dijo otra cosa. Cambia D-23, que ponía siempre el del diccionario.
    - En un pasivo o causativo, si lo primero que dijo la IA es de su verbo base (덮다 «cerrar») y no suyo, va lo de la IA, en rojo.
    - «leerse» y «ser leído» son lo mismo; solo vale para lo primero que dijo.
    - Tras un número, la palabra con la que se cuenta. No cuentan 한, 네, 너, 이 ni 일 solos: 친구가 한 말 es «lo que dijo mi amigo».
    - Una frase como «en realidad» no elige el sustantivo que comparte una palabra con ella, si la palabra también es adverbio.
    - Lo que el diccionario solo define, sin traducir, lleva la palabra de la IA, en rojo. Sin IA, la definición va sin la nota «(EXPRESIÓN DE RESPETO)».
  - En la lista de Estudio sigue sin entrar lo de la IA si el diccionario tiene la palabra (D-23).
- **Medido el 2026-12-25** con oraciones del diccionario y páginas inventadas, no con las de Jorge. Diario con 12 errores puestos: Flash-Lite vio 9; Helium y Hydrogen, los 12. Frases que suenan a español: Helium vio 7 y 9 de 10 pensando poco, y las 10 pensando mucho. Página de workbook de 8 respuestas: 3.8 Flash juzgó bien 5; Helium y Hydrogen, 7. Significado de 112 palabras en su oración: Flash-Lite 105, Hydrogen 110; pensar más no lo cambia. Con las mismas respuestas, las reglas nuevas cambian 4 tarjetas de 112 con Helium y 3 con Hydrogen, todas para bien.
- **Costo estimado** con seis páginas de workbook y seis de diario por semana, todo en «Mucho»: unos 13 dólares al mes, más 1 o 2 de lo que no se midió. Lo que más baja el gasto es «¿Cómo digo?» en «Poco» (unos 2,50 al mes) y el significado en «Poco» (unos 1,40).
- **Opciones descartadas:**
  - *Pensar poco en lo rápido:* fue la primera propuesta, más barata y de segundos; Jorge prefirió «Mucho» en todo, con el control a mano.
  - *Un solo control para todo:* bajar el gasto de «¿Cómo digo?» bajaría también la corrección.
  - *Cambiar también el modelo que ya estaba elegido a mano:* mueve algo puesto a propósito.
- **Cómo cambiarlo en el futuro:** `GeminiChoice.kt` (modelos, niveles y el cambio de una vez), `AppSettings.kt` (`thinkingFor`), `Providers.kt` (`GeminiProvider`, `CorrectionRequest.readTimeoutMs`), `ListenApi.kt`, `SettingsScreen.kt`, `DiarySettings.kt`; significado: `WordSense.kt` (`counted`, `there`, `byPassive`, `fromBase`, `adverb`, `readable`). Pruebas en `GeminiChoiceTest.kt` y `WordSenseTest.kt`.

---

## D-31 · El español del diccionario, corregido por Jorge, y el significado más usado primero
- **Fecha:** 2026-12-25
- **Contexto:** El español del 한국어기초사전 a veces es raro (배고프다 «hambriento, famélico», 간장 «ganjang, salsa de soja»), y a veces está bien pero el primer significado es poco usado (만나다 «confluirse», que es de dos ríos). Las tarjetas y Estudio toman de ahí el texto (D-06). Jorge revisó una tabla con las palabras de 1급 y 2급.
- **Decisión:**
  - **Un archivo aparte, escrito a mano:** `spanish_fixes.tsv`, con 333 textos nuevos de 297 palabras y 47 palabras donde sale primero otro significado. Es la misma lista que lleva Maru: se cambian juntas. Los archivos del diccionario no se tocan, y llevan la misma licencia (CC BY-SA 2.0 KR).
  - **El texto viejo se guarda para comparar** (`DictSense.before`, `everySpanish`), nunca para mostrar. Sin él, de las 45 correcciones que tocan palabras que Jorge ya tenía, 25 se habrían ofrecido como «otro significado», porque el texto nuevo no comparte nada con el viejo (D-24). También sirve para reconocer lo que la app guardó sola (D-25) y lo que dice la IA.
  - **Los significados se marcan, no se mueven** (`DictDetail.first`, `usual`, `usualFirst`): el inglés va por su orden (`senses_en.tsv`). El inglés corto de un verbo es el del significado que sale primero: 돌아가다 «regresar · go back», no «spin».
  - **타다 «subir a» y 들다 «llevar en la mano»** van antes que «arder» y «entrar», salvo donde la partícula más cercana dice que no: 불이 타요, 마음에 들어요. 새 «nuevo», 이 «este», 그 «ese» y 저 «aquel» van primero solo si se sabe que la palabra no es sustantivo.
  - **Lo guardado no cambia solo (D-20):** las palabras de Estudio y las tarjetas de Anki siguen con el texto que tienen.
  - Una corrección solo se aplica si el significado todavía dice lo que decía al revisarlo. Si el diccionario se arma de nuevo y cambia, la prueba `cadaCorreccionEsDeUnSignificadoQueElDiccionarioTiene` lo avisa.
- **Medido el 2026-12-25** con el diccionario, antes y después. En 10.050 palabras, fuera de la lista solo cambian las que copian el texto de una de ella (끓이다, «de 끓다: hervir») o el orden de los homónimos de 타다, 들다 y 시. Con el significado dicho en español y una oración del diccionario, elige el correcto 2.531 veces de 2.667 (antes, 2.011) y en ninguna peor. Sin nada que diga el significado, 들다 «llevar en la mano» acierta 16 de 17 (antes, 0) y 타다 «subir a», 39 de 40 (antes, 34). A cambio, «entrar» baja de 145 a 122 de 145 y «arder» de 20 a 14 de 20: son frases sin partícula cerca (검게 탄 피부) o de otro uso con objeto (월세를 들다).
- **Límites:** solo se revisaron las palabras de 1급 y 2급, y casi nunca del cuarto significado en adelante.
- **Opciones descartadas:**
  - *Cambiar los archivos del diccionario:* los genera `tools/build_dictionary.py` y se perdería al armarlo otra vez; además, no quedaría el texto viejo.
  - *Mover los significados de lugar:* el inglés quedaría en el significado de al lado.
- **Cómo cambiarlo en el futuro:** una línea en `app/src/main/assets/dictionary/spanish_fixes.tsv` (y la misma en Maru, `crates/maru-dict/data/spanish_fixes.tsv`). Sin comas dentro de un paréntesis: el significado corto se corta en la primera. Código: `SpanishFixes.kt`, `KoreanDictionary.kt`, `WordSense.kt` (`withoutObject`, `ofType`, `savedFrom`), `CardMeanings.kt` y `WorkbookCards.kt` (`hintOf`). Pruebas en `SpanishFixesTest.kt` y `WordSenseTest.kt`.

## D-32 · Verbos con objeto y sin él, el español sin la palabra en nuestras letras, y la PC que cierra bien
- **Fecha:** 2026-12-25
- **Contexto:** Cinco fallos que quedaron de la revisión de D-31. 타다 y 만나다 decían «Intransitivo · N이/가», como si 버스를 타요 estuviera mal. 외할머니 se guardaba como «oehalmeoni, abuela materna». 리, en 그럴 리가 없다, salía «ri», la distancia. Sin el analizador, 들어요 era siempre 듣다. Y cerrar la ventana de la PC durante una consulta dejaba el archivo de datos abierto.
- **Decisión:**
  - **Dos patrones:** si el significado que sale primero admite objeto pero no siempre lo lleva, la línea es «Transitivo e intransitivo · N에 o N을/를 타다». En `verb_usage.tsv`, que lee Maru, el papel sigue siendo `intransitive` y solo cambia el patrón: el formato es el mismo.
  - **En Estudio, sin la palabra escrita con nuestras letras,** cuando queda otra traducción. Se quedan los préstamos (로봇 «robot»), los nombres propios (con mayúscula) y las que no tienen otra cosa (김치 «kimchi»). Lo guardado no cambia solo (D-20), y la app lo sigue reconociendo como suyo.
  - **리 «posibilidad, razón»** entra en `spanish_fixes.tsv` y va primero; tras un número (천 리) sigue siendo la distancia.
  - **Sin el analizador, manda la palabra de antes** si el diccionario tiene esa frase corta («마음에 들다»). Con el analizador, manda él, como siempre. 잘 y 참 no se tocan: casi siempre son «bien» y «de veras».
  - **Al cerrar la PC** se espera la consulta que iba a medias (hasta 10 s) y se cierran también las conexiones que Room pierde si se cancela mientras las abre.
- **Medido el 2026-12-25** con todo el diccionario, antes y después:
  - Uso: cambian 866 verbos de 10.878, todos de «Intransitivo» a los dos patrones. Kotlin y `tools/export_verb_usage.py` dan lo mismo en todos.
  - Estudio: 572 palabras pierden la romanización (59 de 1급 a 3급).
  - Sin analizador: de 2.982 oraciones que dudaban entre dos palabras, acierta 2.150 (antes 1.997) y no empeora ninguna.
  - Cuál de los verbos que se escriben igual, si solo se sabe la oración: de 5.285, acierta 2.974 (antes 2.958). 타다 mejora en 18 y empeora en 2 (커피에 설탕을 타다, «mezclar»).
  - Cierre: 40 veces con seis lecturas, una escritura y una pantalla observando, también con la PC ocupada: ningún archivo abierto. Con el `close()` de antes, el programa de la prueba se cayó las dos veces.
- **Límites:** «N이/가 o N을/를» no dice qué cambia entre uno y otro (움직이다: moverse, mover algo). Los verbos con objeto solo en otro significado (비를 내리다) siguen como estaban. La caída no se vio en la app de Jorge, solo en la prueba.
- **Opciones descartadas:**
  - *Que cualquier verbo de dos patrones gane si la oración tiene objeto:* mejoraba 71 y empeoraba 67 (달걀을 깨다 «romper» pasaba a «despertar»). Solo lo hace el que Jorge adelantó en D-31.
  - *Elegir también por la partícula de antes:* +5 y −1; no compensa.
- **Cómo cambiarlo en el futuro:** `VerbUsage.kt` (`withAndWithoutObject`) junto con `tools/export_verb_usage.py` y, en Maru, `nikl_verbs.rs`; `WordSense.kt` (`withoutSpelling`); `DictionaryLookup.kt` (`byPhrase`, `rank`); `desktop/CloseDatabase.kt`. Pruebas en `VerbUsageTest`, `CardDetailsTest`, `SentenceBreakdownTest`, `CloseDatabaseTest` y `DesktopAuditFixesTest`.

---

## D-33 · Workbook en un chat: hacer la página con una IA externa y traer el resumen
- **Fecha:** 2026-12-26
- **Contexto:** Jorge corrige páginas del libro en la app de Gemini y quería registrarlas como en Workbook y elegir qué mandar a Anki. «Compartir con un chat» ya lo permitía a medias: exige la foto, la IA contesta solo en JSON (no se conversa) y, si la página ya estaba corregida, el prompt pide revisarla otra vez desde cero.
- **Decisión:** como en «Chat externo» (D-18), dos prompts y un pegado, en la misma página del workbook:
  - **«Copiar prompt para empezar»** (`Prompts.workbookChatStart`): lleva el nivel, la gramática de la lección y toda la de la lista (D-34). La IA va ejercicio por ejercicio con las mismas pistas que «Pedir pistas», espera la respuesta y la corrige. La respuesta modelo, solo si se escribe «respuesta».
  - **«Copiar prompt de resumen»** (`Prompts.workbookChatSummary`): sirve también si la página se hizo sin el primero. Pide pasar las correcciones ya dadas sin corregir otra vez, con la primera respuesta de cada ejercicio.
  - **El resumen usa el formato de la revisión directa** más `"ayuda"`, así que la página queda igual que una revisada con foto: correcciones, práctica en voz alta, «REPASADO · N», reemplazo y tarjetas (`WorkbookStage.CHAT`, `fromChat`). Lo que salió con ayuda del chat cuenta como «difícil»; lo impreso, igual que antes. Las palabras por las que se preguntó entran con el vocabulario de la página, como vistas.
  - **La página no se pierde mientras tanto:** al copiar cualquiera de los dos queda anotado que falta el resumen, con la gramática de ese momento, y ya no cuenta como borrador vacío.
  - **Está dibujado en «?» › «Cómo se usa»** («Workbook en un chat»), a pedido de Jorge: dos columnas, qué haces en la app y qué en el chat, con flechas. Es un recorrido aparte porque la ida y vuelta no se entiende en una lista de pasos; el de Workbook remite a él.
  - **Pegar el prompt en vez de la respuesta da un aviso** en toda la app (`extractJsonObject`, `Prompts.ONLY_JSON`): su ejemplo de formato es un JSON válido y se registraba como si fuera de Jorge.
- **Límites:** solo en el celular, como Workbook. En una página que ya tiene pistas de la app, la tarjeta sale solo si se copió un prompt antes; al traer el resumen, reemplaza esas pistas. Lo que cuenta depende de que la IA recuerde bien el chat: en uno muy largo puede olvidar ejercicios, y se le puede pedir el resumen otra vez.
- **Opciones descartadas:**
  - *Llevarlo por «Chat externo»:* no guarda ejercicios ni la página, y trae como mucho 12 oraciones.
  - *Otro proveedor en «REVISAR CON»:* ahí se elige quién lee la foto, y esto no la usa.
- **Cómo cambiarlo en el futuro:** los prompts en `Prompts.kt`; la lectura en `Parsers.kt` (`parseDirectReview`); la tarjeta en `WorkbookScreens.kt` (`ChatCard`) y `WorkbookViewModel.kt` (`chatPrompt`); el diagrama en `Features.kt` (los pasos), `FlowDiagramLayout.kt` y `FlowDiagram.kt`. Si cambia un botón o un paso, cambia también ahí. Pruebas en `WorkbookChatTest.kt`, `FlowDiagramLayoutTest.kt`, `FlowDiagramTest.kt` (PC), `WorkbookStoreTest.kt` y `EmulatorFlowsTest.kt`.

---

## D-34 · Pistas según el tipo de ejercicio, la gramática que de verdad practicaste y las variaciones de libro
- **Fecha:** 2026-12-27
- **Contexto:** al leer el prompt para empezar en un chat, Jorge vio que su lista de gramáticas estaba incompleta y que la regla «no des la gramática de la lección como pista» estorba en los ejercicios combinados, donde lo difícil es elegirla. Además, «V-다 보면» no salía al agregarla.
- **Decisión:**
  - **La pista depende del ejercicio**, en el chat y en «Pedir pistas». Si practica la gramática de la lección, la IA no la repite, como antes. Si es combinado, de repaso o no dice cuál usar, da 2 o 3 que encajan (también la de la lección y las últimas que practicó) con su matiz, sin decir cuál va. Si trae las opciones impresas, dice en qué fijarse. En la duda, combinado. Sin gramática elegida, el prompt aclara que una página de repaso puede tener varias o ninguna.
  - **La lista separa lo practicado de lo que no** (`LessonContext.Studied`). Primero lo practicado, de lo último a lo más antiguo; aparte, lo que está en la lista y nunca usó, para que la IA no lo dé por sabido. En el chat van todas; en «Pedir pistas», que gasta de la clave, hasta 30, primero las practicadas. Antes iban primero las que tocaba repasar, así que las recién practicadas quedaban fuera.
  - **Una variación lleva a la expresión del diccionario** (`GrammarVariations`): quita el paréntesis final, busca el espacio, pasa el verbo a su forma base y deshace la contracción -다가 → -다. Así «V-다보면» es -다가 보다 y «V-게 되면», -게 되다. Solo vale si la expresión entera está en el diccionario.
  - **Se guarda como la escribió**, sin la base entre sus variantes: -다 보면 («si sigues…») y -다 보니 («de tanto…») son dos gramáticas, cada una con su repaso. La explicación dice «Es una forma de…» y la IA completa el matiz, igual que con las que el diccionario tiene por partes.
  - **Si está bien escrita pero no hay significado** (-기는 하지만), el cuadro lo dice. Antes no salía nada y parecía un fallo. «-(으)면 (으)ㄹ수록», sin el segundo guion, ya no sale como mal escrita.
- **Medido el 2026-12-27** con el diccionario de la app: de 32 variaciones de libro, antes reconocía 3; ahora, 29 (las otras 3 no están en el diccionario). De 15 formas trampa, ninguna se confundió; de 3804 expresiones con una letra cambiada al azar, 3 pasan por la variación (-을 따름이자, que es 이다 conjugado).
- **Límites:** qué tipo de ejercicio es lo decide la IA al ver la página. Las variaciones no se usan en el repaso rápido ni en las tarjetas, que buscan oraciones con la gramática exacta: por -다 보면 saldrían las de -다 보니.
- **Opciones descartadas:**
  - *Quitar la regla de la lección:* en un ejercicio de -느라고, la pista sería «usa -느라고».
  - *Preguntar el tipo de ejercicio en la app:* una página puede mezclarlos.
  - *Una lista de excepciones (-다 보면 → -다가 보다):* habría que ampliarla con cada libro.
- **Cómo cambiarlo en el futuro:** `Prompts.kt` (`workbookChatStart`, `workbookHints`), `LessonGrammar.kt` (`previousGrammar`), `GrammarVariations.kt`, `GrammarSuggest.kt`, `DictionaryExplain.kt` (`explainGrammar`, `references`), `StudyEditorDialogs.kt`. Pruebas en `GrammarVariationsTest.kt`, `LessonGrammarTest.kt` y `WorkbookChatTest.kt`.

---

## D-35 · Buscar una gramática en páginas que la explican, y llevar a Anki una oración suelta (texto, foto o audio)
- **Fecha:** 2026-12-27
- **Contexto:** el diccionario no trae el significado de algunas gramáticas de libro (-기는 하지만), y Jorge propuso que una IA las busque en recursos gratis. Además, para llevar a Anki una oración del audio de un ejercicio, o una escrita a mano, había que ir a Anki y llenar todo.
- **Decisión, «Buscar con IA»:**
  - **La app busca y lee las páginas, y la IA que ya usa las resume** (`GrammarWeb`, `GrammarSearch`): How to Study Korean, Tammy Korean y GO! Billy Korean. La respuesta trae los enlaces de las páginas que la app leyó de verdad; un número de página inventado se descarta. Si no encuentra ninguna, la IA la explica igual y la app lo dice.
  - **Llena solo lo vacío** del cuadro, y Jorge revisa antes de guardar. La explicación queda en `ExplanationStore`, así que la ficha ya la tiene.
- **Decisión, «Agregar oraciones»** (`SentenceMiner`, `AddSentencesScreen`):
  - **Texto, foto o audio, y siempre se puede sin IA.** La IA propone y las tarjetas se mandan después de revisarlas, con el mismo formato, mazo, control de duplicados y envío que las de Workbook. Llevan la etiqueta `diario::oracion`.
  - **El audio de la tarjeta se elige**, para todas o una por una: el trozo original o la voz de Gemini (pedido de Jorge).
  - **Los trozos los corta la app por las pausas** (`SpeechParts`); Gemini solo dice qué trozos forman cada oración. Las horas que da un modelo se corren, y una palabra cortada arruina la tarjeta. Inicio y fin se ajustan a mano.
  - **Oír solo con Gemini**, que es el único de los tres que recibe audio. Van trozos numerados a 16 kHz, unos tres minutos por pedido y hasta cuatro pedidos cada vez.
  - **Cada sistema convierte el audio con lo suyo:** `MediaCodec` en Android y el convertidor de Windows en la PC. Sin dependencias nuevas. Los OGG solo se leen en el celular.
- **Límites:** solo archivos de audio, no videos ni grabar con el micrófono. Lo preparado dura hasta cerrar la app. «Buscar con IA» depende de que esas tres webs sigan igual: si una cambia, esa deja de dar resultados y las otras siguen.
- **Opciones descartadas:**
  - *La búsqueda de Google dentro de Gemini:* sus condiciones no dejan guardar los resultados, y la explicación tiene que quedar en la ficha.
  - *TOPIK Guide:* rechaza la lectura automática (403). Se abre como antes, desde «Buscar en internet». *Korean Wiki Project:* su `robots.txt` no permite su buscador.
  - *Pedirle a Gemini los segundos de cada oración:* ver arriba.
  - *Una lista de oraciones propia en la app:* las oraciones se repasan en Anki.
- **Medido el 2026-12-27:** de 10 gramáticas, 9 encontraron página en 2 a 6 segundos («하도 A/V-아서/어서» no). Con el convertidor de Windows, un diálogo de 17 segundos en MP3 o M4A tarda medio segundo y sale en 6 trozos, uno por oración.
- **Cómo cambiarlo en el futuro:** las webs, en `GrammarWeb.kt`; los prompts, en `Prompts.grammarFromWeb` y `MiningPrompts`; las pausas, en `SpeechParts` (`Recording.kt`); los topes, al final de `SentenceMiner.kt`. Pruebas en `GrammarWebTest`, `MinedSentencesTest`, `RecordingTest` y `DesktopMiningTest`.
