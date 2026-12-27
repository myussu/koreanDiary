# Pruebas con el emulador (para Claude Code)

Esta guía es para probar la app en un emulador de Android desde la PC, con Claude Code manejando `adb`.
También sirve en el celular, pero **siempre con la versión de prueba**: nunca instales la de depuración
encima de tu diario de verdad.

## La versión de prueba

La compilación de depuración es la versión de prueba:

| | Tu app | Versión de prueba |
|---|---|---|
| Nombre | 일기 Diario | **Diario prueba** |
| applicationId | `com.jorge.koreandiary` | `com.jorge.koreandiary.prueba` |
| Datos | tus diarios | aparte, empieza vacía |
| IA | Gemini o Azure reales | **respuestas fijas** (se puede apagar) |
| Actualización | desde GitHub | no se actualiza sola: se compila de nuevo |

Las dos se instalan una al lado de la otra. La versión de prueba usa la misma llave de firma, pero como
es otra app, no puede tocar los datos de la tuya.

```bash
# Compilar e instalar (emulador encendido o celular conectado)
./gradlew :app:installDebug

# Abrirla
adb shell am start -n com.jorge.koreandiary.prueba/com.jorge.koreandiary.MainActivity

# Empezar de cero (borra solo los datos de la versión de prueba)
adb shell pm clear com.jorge.koreandiary.prueba
```

No uses `installRelease` ni un APK de GitHub para probar: esas versiones son tu app de verdad.

### Respuestas fijas

En la versión de prueba, Gemini y Azure no usan la red ni piden clave: contestan siempre lo mismo
(`shared/.../ai/FixedResponses.kt`, con tests en `FixedResponsesTest`). El proveedor por defecto arranca
en Gemini. El interruptor está en **Ajustes › IA › Versión de prueba › Respuestas fijas**.

Con respuestas fijas funcionan:

- Revisar: corrección, más natural, escena viva y tono en escenas.
- «¿Cómo digo?».
- «Actualizar».
- Las explicaciones de las sugerencias.
- El repaso rápido.
- Las fotos del workbook (pistas y revisión) y sus tarjetas para Anki (con la voz del celular en vez de la de Gemini).

Necesitan la IA real (Gemini con clave): **Hablar y escuchar** (voz en vivo y pódcast) y los dibujos de
Claude.

Errores fijos para probar Revisar y Verificar:

- «만나요» en una oración con «어제» → «만났어요» (conjugación).
- «친구을» → «친구를» (partícula).
- «학교에서 가요» → «학교에 가요» (partícula).
- Si hay dos oraciones o más, la última sin error vuelve como «más natural» («정말 …»).

### Ayudas que solo existen en la versión de prueba

`adb shell input text` no escribe coreano. Para no depender de un teclado coreano:

- **«Usar texto de prueba»** en «¿Esto es lo que escribiste?» de Revisar: pone `어제 친구을 만나요. 공원에 갔어요.`, que trae dos errores fijos y una oración «más natural».
- **«Prueba: bien»** y **«Prueba: mal»** en el repaso rápido: responden la tarjeta sin escribir.
- **«Forzar un cierre»** en Ajustes › IA: cierra la app para probar el aviso del inicio.

Si hace falta escribir coreano de verdad, instala [ADB Keyboard](https://github.com/senzhk/ADBKeyBoard),
actívalo como teclado y usa:

```bash
adb shell am broadcast -a ADB_INPUT_TEXT --es msg '어제 친구를 만났어요.'
```

## Pruebas automáticas en el emulador

`app/src/androidTest` abre la app entera y prueba sola lo que solo pasa en Android: salir del workbook mientras la
IA lee la página, girar el celular, tocar fuera de un diálogo, revisar otra vez con un chat, agregar una palabra a
mano, hacer una página del workbook en un chat, buscar una gramática con IA y sacar oraciones de un audio. Usa las respuestas fijas: no gasta IA ni pide claves.

```bash
# En Git Bash, con el emulador encendido. ANDROID_SERIAL elige el equipo: sin él corren en todos los conectados, también en tu celular
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest
```

- Corren en «Diario prueba», nunca en tu app: si el identificador fuera el de tu app, se detienen antes de escribir.
- Al terminar, Gradle desinstala «Diario prueba» **con sus datos**. Si tenías algo armado ahí para probar a mano, se pierde.
- El informe queda en `app/build/reports/androidTests/connected` y las capturas en `app/build/outputs/connected_android_test_additional_output`.
- `FixedProvider.gate` deja a la IA esperando a mitad de un pedido hasta que la prueba la suelta.
- GitHub Actions no las corre (no tiene emulador): córrelas aquí antes de publicar un cambio en una pantalla.

## Leer la pantalla y tocar

Los `testTag` salen como `resource-id` (la raíz tiene `testTagsAsResourceId`, y cada diálogo con etiquetas también, porque un diálogo es otra ventana). Los botones también se
encuentran por su texto, que es el mismo que dice «Qué puede hacer la app».

```bash
adb shell uiautomator dump /sdcard/pantalla.xml && adb pull /sdcard/pantalla.xml
adb exec-out screencap -p > pantalla.png
adb shell input tap X Y
```

| resource-id | Qué es |
|---|---|
| `inicio_nueva_pagina`, `inicio_estudio`, `inicio_ajustes`, `inicio_escenas`, `inicio_workbook`, `inicio_hablar` | botones del inicio |
| `version_prueba` | aviso «Versión de prueba» del inicio |
| `aviso_cierre` | aviso de cierre por error |
| `hoja` | el lienzo de la página |
| `confirmar_texto`, `texto_de_prueba` | el texto a confirmar en Revisar y su botón de prueba |
| `reemplazar_repaso` | la casilla «Reemplazar el repaso anterior de esta página» en Revisar |
| `estudio_agregar`, `editor_palabra_forma`, `editor_palabra_guardar` | agregar una palabra a mano en Estudio |
| `importar_txt`, `importar_json` | los campos para pegar de «Importar» |
| `repaso_recuadro`, `repaso_prueba_bien`, `repaso_prueba_mal`, `repaso_copia_comprobar`, `repaso_copia_bien`, `repaso_copia_mal`, `repaso_oracion`, `repaso_palabra`, `repaso_palabra_agregar`, `repaso_palabra_partes`, `diccionario`, `diccionario_todo`, `repaso_usa`, `repaso_traducir`, `repaso_traduccion`, `repaso_casi`, `explicacion_partes` | el repaso rápido |

### Escribir en la hoja

Por defecto **«Solo el S Pen dibuja»** está encendido: el dedo (o `input tap/swipe` normal) no escribe.

- Usa la fuente stylus: `adb shell input stylus swipe X1 Y1 X2 Y2 300`.
- Para trazos con curvas: `adb shell input stylus motionevent DOWN X Y`, varios `MOVE X Y` y `UP X Y`.
- O apaga «Solo el S Pen dibuja» en Ajustes › Escritura.

Unos garabatos bastan para probar el flujo: el texto se confirma (o se cambia con «Usar texto de prueba»)
antes de enviarlo.

El reconocedor de escritura (ML Kit) descarga su modelo la primera vez (unos 20 MB), así que el emulador
necesita red. Conviene una imagen de sistema con Google Play o Google APIs.

### Cierres

```bash
adb logcat -d -b crash
adb logcat -d -s AndroidRuntime:E
```

Si la app se cierra, al abrirla otra vez el inicio muestra «La app se cerró por un error» con
«Copiar detalle». El detalle queda en `noBackupFilesDir/cierre.txt`, fuera de las copias.

## Qué probar

Marca cada punto y anota lo que falle: pantalla, pasos, qué esperabas, qué pasó y captura. En un cierre,
agrega el detalle del aviso o el logcat.

### Inicio y navegación

- [ ] El inicio muestra «Versión de prueba…» con «La IA contesta con respuestas fijas».
- [ ] «?» abre la lista con buscador; «Cómo se usa» abre los recorridos; «Ver cómo se usa ›» salta al de cada grupo.
- [ ] «Workbook en un chat», en «Cómo se usa», sale en dos columnas (la app y el chat) con flechas: ninguna atraviesa un recuadro, tampoco con la letra grande de Android ni en modo oscuro.
- [ ] Atrás (gesto o botón) vuelve de cada pantalla sin cerrar la app.
- [ ] Girar el celular en el inicio, en una página y en Estudio no pierde lo que estaba en pantalla. En horizontal, el inicio se desplaza entero hasta «Nueva página», los tres botones y la lista.
- [ ] Detalles que se veían mal: «SUGERENCIAS» en un renglón; los tipos de corrección con tilde («conjugación», «partícula»); plurales («1 palabra nueva», «1 usada bien»); «-다가» sin número en las sugerencias; la pista del estándar entre comillas («달»), sin «ej.:»; la frase de «¿Cómo digo?» y las correcciones se desvanecen abajo si hay más; «Ver cómo se usa ›» cae justo en el recorrido; la versión de prueba no muestra «Reintentar» al buscar actualización.
- [ ] Modo oscuro (Ajustes › General): nada queda ilegible (texto negro sobre negro, botones invisibles).

### Diario

- [ ] Modelo de escritura sin Wi-Fi: `pm clear`, Wi-Fi apagado y solo datos móviles (`adb shell svc wifi disable`). «Revisar» baja el modelo con datos; si no hay red, en 90 s como mucho dice en español «Sin conexión…» o «tarda demasiado». Lo mismo con «Actualizar» y con «Comprobar» del repaso rápido. Ningún aviso en inglés, y el aviso no tapa la hoja (máximo tres renglones, con ✕).
- [ ] «Nueva página» trae sugerencias; tocar una abre lo que dice el diccionario, sin IA: significado, origen (은메달 = 은 銀 + medal), cómo se une una gramática (-을 tras consonante · -ㄹ tras vocal), ejemplos y abajo «Del diccionario 한국어기초사전». Una que el diccionario no tiene sale con «Según la IA» (con respuestas fijas, «significado de prueba»). En una palabra nativa (꿈꾸다), «¿De qué partes se forma?» trae las partes marcadas «Según la IA».
- [ ] Escribir en la hoja (stylus), Borrar, «+ Línea», Deshacer y Rehacer.
- [ ] «¿Cómo digo?»: escribir una idea, ver la ayuda por partes (palabras → «Más ayuda» → «Ver la frase»).
- [ ] «Actualizar» suma sugerencias según lo escrito.
- [ ] «Revisar» → «Usar texto de prueba» → revisar con Gemini:
  - salen dos correcciones en la oración 1 y «~» más natural en la 2;
  - arriba, la línea de niveles (bien / corregir / más natural).
- [ ] «Descartar» en la más natural la quita.
- [ ] Reescribir debajo y «Verificar»: marca como reescrita la que coincide; «Hecho» marca a mano.
- [ ] Revisar otra vez con un chat: en una página ya revisada, «Revisar» → «Reemplazar el repaso anterior de esta página» → «Compartir con un chat». «Pegar» queda al lado de «Revisar» aunque cierres el cuadro, salgas de la página, gires el celular o el primer pegado no se pueda leer. Al pegar la respuesta buena, desaparece y el repaso anterior queda reemplazado.
- [ ] En «¿Esto es lo que escribiste?», «Pega la respuesta del chat» y «¿Cómo digo?», girar el celular no borra lo escrito, y un toque fuera de los dos cuadros no los cierra («Cancelar», «Cerrar» o atrás, sí).
- [ ] La página del diario cuenta para la racha en cuanto tiene algo escrito, aunque tenga correcciones pendientes.
- [ ] «Descartar» una más natural y «Hecho» en una corrección cambian el aviso de abajo por lo que queda («Queda 1 corrección por reescribir», «Todas las correcciones reescritas ✓»).
- [ ] Con «+ Línea» activo, el aviso sale encima de la barra y no tapa el primer renglón.
- [ ] La barra de la hoja: si no caben, las herramientas se desvanecen en el borde y se deslizan; «Rehacer» se alcanza.

### Escenas

- [ ] «Nueva escena» trae dos gramáticas ★ aparte de las sugerencias.
- [ ] Escribir 바다, 봄, 반달 o 새벽 (con texto confirmado o ADB Keyboard) hace aparecer su dibujo en la franja de abajo.
- [ ] 눈을 감았어요, 해 주세요 y 한 달 no traen nieve, sol ni luna.
- [ ] Una escena con correcciones pendientes no cuenta para la racha; al reescribirlas (o «Hecho» en todas), sí.
- [ ] Revisar una escena trae la escena viva y el tono (luz de color desde abajo).
- [ ] «Dibujos»: la lista por zona, «Prueba una palabra» con 봄바람 (viento) y 반달곰 (oso).
- [ ] Sin tocar la hoja por 30 s, la escena se queda quieta; al tocar, sigue.

### Estudio

- [ ] «Importar» con un TXT de gramática (`Unit 1: V-고 싶다 | A/V-(으)니까`): entra a «Gramática».
- [ ] «Importar» › «Leer respuesta» con un JSON copiado de un chat con barras de Markdown (`{ "palabras": \[ { "forma_base": "가다", "tipo": "verbo" } \], "gramatica": \[\] }`): lo lee igual. Uno roto de verdad avisa en una o dos líneas («JSON inválido: … (carácter N, cerca de «…»)»), sin repetir el texto entero.
- [ ] «Importar»: con algo pegado, girar el celular no lo borra.
- [ ] Vocabulario › «+ Agregar»: al escribir 먹다 se marca solo «Verbo», y con 빨리, «Adverbio». Si tocas otro tipo, queda el tuyo.
- [ ] «Chat externo» (tercera pestaña de «Hablar y escuchar») › «Registrar en Estudio» y volver atrás enseguida: al abrir otra vez esa conversación sale lo que se registró, sin el botón, y cada palabra cuenta una sola vez.
- [ ] Estudio › «Vocabulario» › una palabra que entró del workbook › «Mandar a Anki», con AnkiDroid: el mensaje termina en «Lleva la
  oración de tu libro» y la tarjeta trae la oración de la página, su traducción y el inglés. Cuál página va se prueba en `BookCardsTest`.
- [ ] Pestañas Resumen, Vocabulario, Gramática, Por revisar y Para agregar.
- [ ] Diccionario: revisar una página (respuestas fijas) agrega a la lista las palabras que existen (con significado del diccionario) y manda a «Por revisar» las que no. Importar una lista con una palabra inventada dice «… no están en el diccionario: quedaron en «Por revisar».». Ajustes › General › Fuentes nombra el 한국어기초사전.
- [ ] Tocar un ítem de la lista abre su memoria, tus oraciones y lo que te corrigieron.
- [ ] «Gramática»: si alguna no está en el diccionario ni en el estándar, sale el filtro «Sin diccionario (N)» y «No en dicc.» en su fila; al
  abrirla dice a cuál se parece (`gramatica_sin_diccionario`). Si todas están, no hay filtro. Para tener una, «+ Agregar gramática» con
  -느라구 y «Guardar de todos modos». Cuáles se reconocen se prueba en `GrammarPiecesTest`.
- [ ] «+ Agregar gramática» con «V-다 보면»: sale «Forma de -다가 보다» (`editor_gramatica_sugerencia_0`); al tocarla rellena el significado y un
  ejemplo con -다 보면, y el patrón sigue siendo el tuyo. Con «V-기는 하지만», «Está bien escrita, pero el diccionario no trae su
  significado» (`editor_gramatica_sin_significado`). En la ficha, «Diccionario / Explicar» dice «Es una forma de -다가 보다». Las demás
  formas se prueban en `GrammarVariationsTest`.
- [ ] «Buscar con IA» (`editor_gramatica_buscar`): con respuestas fijas no usa la red y trae una página de prueba. Con la IA real, prueba -느라고:
  tarda unos segundos, explica en español y «De estas páginas» (`explicacion_fuentes`) abre las lecciones. Un significado escrito antes
  no se cambia: sale «Usar este significado». Si una web cambia, falla
  `lasPaginasDeGramaticaSeLeenDeVerdad` en las pruebas del emulador; `GrammarWebTest` usa páginas fijas y no se entera.
- [ ] «+ Agregar» (desde «Resumen») › «Oración para Anki» (`estudio_agregar_oracion`): «Agregar sin IA» deja la oración tal cual y «Editar» le
  pone la traducción; «Agregar con IA» la trae hecha. «친구을» sale con «Posible error». «Foto» y «Audio» abren el selector del sistema.
  Con un audio: «▶ Oír» suena solo ese trozo, «−» y «+» lo mueven, y «Audio original» o «Voz de Gemini» vale para todas o para una.
  Salir y volver no pierde nada. Con AnkiDroid, «Enviar N a Anki»: la que lleva el audio original suena igual que «▶ Oír», y al
  volver sale «ya en Anki». Con la IA real: que cada oración tenga su trozo, no el de al lado.
- [ ] Kiwi: Ajustes › Escritura › «Descargar analizador (84 MB)» (`kiwi_descargar`; con datos móviles pide «Descargar igual», `kiwi_descargar_igual`) baja de verdad el modelo, también en la versión de prueba: «Bajando… N de 84 MB» y luego «Listo: Kiwi 0.25.0, 93 MB en el celular.» (`kiwi_estado`). En el repaso rápido, toca 들어요 en una oración con 음악을: sale «Elegida por la oración» (`diccionario_por_oracion`) y 듣다 primero; con 가방을, 들다. «Quitar» (`kiwi_quitar`) lo borra y todo sigue como antes. Si al usarlo sale «No se pudo cargar el analizador…», «Reintentar» (`kiwi_reintentar`) prueba a cargarlo otra vez. En una tarjeta de gramática -는 동안, escribe 먹으면서: «El verbo está bien (먹다), pero usaste «-으면서» …».
- [ ] Kiwi en la escena viva y en «Revisar» (con el analizador bajado): en una escena escribe 어제 산 옷이 예뻐요: no sale la montaña; 주말에 산에 갔어요, sí. En una página del diario con una palabra de tu lista bien usada en una oración sin corrección (p. ej. 영화), «Revisar»: en «Memoria del repaso» esa palabra queda repasada aunque la IA no la haya puesto en «usados» (las respuestas fijas de la versión de prueba solo nombran lo sugerido en la página: usa una palabra de tu lista que no esté entre las sugerencias).
- [ ] «Desglosar» (repaso rápido): cierra una tarjeta y toca «Desglosar» (`repaso_desglosar`) junto a «Escuchar». En el recuadro (`repaso_desglose`) sale «CÓMO SUENA» con la oración entre corchetes y lo que cambia en color (`desglose_suena`, p. ej. [어제 친구를 만나써요]), cada palabra con su forma de diccionario y significado, y debajo sus partículas y terminaciones (-었- pasado · -어요 cortés). Con una oración que tenga 마음에 들어요 sale «MODISMOS: 마음에 들다» (`desglose_modismo`). Sin el analizador bajado, sale cómo suena, la forma de cada palabra y una nota de que con el analizador salen también las partículas.
- [ ] «Desglosar la oración» (conversación y escucha): toca una palabra de la IA; en el panel del diccionario sale «Desglosar la oración» (`conv_desglosar`) y muestra lo mismo que en el repaso.
- [ ] «Suena igual» en el repaso: en una tarjeta cuya respuesta sea 먹어요 o 같이, escribe 머거요 o 가치 (con «Teclado»); al «Ver respuesta», «Escribiste «…»: Lo escribiste como suena … Las dos se pronuncian [머거요]» (`repaso_letra`).
- [ ] «Por revisar»: con una palabra mal escrita en «Por revisar» (p. ej. importa una lista con 설겆이 o 괜찬다), sale «Suena igual que «설거지»: ¿quisiste escribir esa?» (`revisar_suena`) y «Usar «설거지»» (`revisar_usar`) la agrega bien escrita y la quita de «Por revisar».
- [ ] Repaso rápido, casi correcta: en una tarjeta de verbo, escribe con «Teclado» la respuesta con una letra mal (먹었어요 → 먹엇어요): «LEÍ» subraya «엇» y sale «Revisa «엇»: la consonante de abajo.» (`repaso_donde`). «Ver respuesta» muestra «Escribiste «먹엇어요»: En «었» va ㅆ abajo, no ㅅ.» (`repaso_letra`) y «Escuchar». Con 머거요 sale «está escrito como suena». En una palabra con sinónimo (학교 → escribe 학원) sale ««학원» significa casi lo mismo que la del hueco…» (`repaso_casi`).
- [ ] Diccionario ampliado: en el repaso rápido toca 같이 o 학교 en una oración: sale «Escuchar» (`escuchar`, se oye la voz del celular) y «Se pronuncia [가치]» / «[학꾜]» (`diccionario_extras`); en 학교, «Mismo hanja: 學 (배울 학, aprender): 대학 (universidad) · …»; en 크다, «Contrarias: 작다 (pequeño)»; en 발, tres «Modismo: …». «Más sobre esto» y la tarjeta de una sugerencia del diario muestran lo mismo debajo del significado, con «Escuchar» al lado.
- [ ] En una palabra: «Corregir» (`palabra_corregir`) abre el campo (`palabra_corregir_campo`); «Guardar» (`palabra_corregir_guardar`) con otra forma la cambia en la lista y mantiene «Usada N veces»; con una que ya está en la lista dice «Ya tienes … quita esta.»; con espacios, «Escribe la palabra en coreano, sin espacios.». «Quitar de mi lista» (`palabra_quitar`) pide confirmar y «Quitar» (`palabra_quitar_confirmar`) la saca de la lista.
- [ ] «Te corrigieron»: con gramática importada, una página nueva cuyas sugerencias traigan una gramática tuya, «Revisar» con «Usar texto de prueba». En Estudio › Gramática, esa gramática muestra «만나요 → 만났어요» en «Te corrigieron».
- [ ] «Tu nivel»: filas por nivel. Si no coincide con Ajustes, aparece el aviso y el botón a Ajustes. No cambia el nivel solo.
- [ ] «Prueba de vocabulario»: tocar algunas palabras, «Siguiente nivel» hasta «Listo» (o «Terminar aquí»). «Tu nivel» muestra el resultado.
- [ ] «Para agregar»:
  - En Gramática, «Agregar» la saca de la lista y aparece en «Gramática» como «del estándar».
  - En Vocabulario, salen las palabras que no conociste en la prueba.
  - «Ya lo sé» la agrega con repaso lejano.
- [ ] «Repaso rápido»:
  - Primero tus oraciones («Tu oración»), luego las del diccionario («Oración del diccionario») y solo para lo que no tiene ninguna, las de la IA («Oración de la IA»).
  - Todas llegan traducidas (`repaso_traduccion`), con lo que falta resaltado y «Traducción según la IA» (con respuestas fijas, «Traducción fija de tu oración con [la parte que falta].»).
  - En una gramática, «Usa:» (`repaso_usa`) dice qué expresa y con qué verbo va: con respuestas fijas, «la gramática de «sentido de prueba»» y «Traducción y pista según la IA»; si la gramática tiene significado en tu lista, sale el tuyo.
  - Con «Respuestas fijas» apagado (Ajustes › IA › Versión de prueba, sin claves) la ronda dice «Sin IA las oraciones van sin traducción…», las palabras muestran «Usa: la palabra de «…»» con el significado del diccionario y «Traducir» (`repaso_traducir`) avisa que falta configurar la IA.
  - Escribe con «Teclado» la misma palabra con otra terminación (p. ej. en una gramática con 먹다, «먹으면서»; «Prueba: mal» no sirve, escribe «x»): sale «El verbo está bien (먹다), pero aquí va otra gramática…» (`repaso_casi`).
  - «Pista» abre hasta tres.
  - «Prueba: bien» cierra la tarjeta.
  - «Prueba: mal», luego «La mía también vale» y «Otra vez».
  - «Ver respuesta», «Siguiente» y al final el resumen con «Otra ronda».
- [ ] Tocar una palabra de la oración (`repaso_oracion`), p. ej. la primera: se abre `repaso_palabra` con «palabra → forma de diccionario» y el bloque del diccionario (`diccionario`: categoría, sentidos en español, origen si tiene, «Del diccionario 한국어기초사전»); «Ver todo» (`diccionario_todo`) abre el resto. Funciona sin internet. En una palabra nativa de dos sílabas o más, «¿De qué partes se forma? (IA)» (`repaso_palabra_partes`) → «Según la IA» y «Partes: …». «Agregar «…» a mi lista» (`repaso_palabra_agregar`) → «… quedó en tu lista…», y en Estudio › Vocabulario aparece como «buscada en el repaso rápido» con el significado del diccionario. Una palabra que el diccionario no tiene → «No está en el diccionario. Según la IA:». Tocarla otra vez (o ✕) la cierra; en la tarjeta siguiente ya no está abierta. Con la tarjeta abierta, la palabra del hueco no responde al toque; al cerrarla, sí.
- [ ] Tras «Ver respuesta» el recuadro (`repaso_recuadro`) sigue en el mismo lugar, vacío, con «Si tienes tiempo, cópiala aquí». «Prueba: bien» (`repaso_copia_bien`) dice «Bien escrita.» con «LEÍ»; «Prueba: mal» (`repaso_copia_mal`), «No coincide…». El resumen la sigue contando en «Vuelven pronto». «Siguiente» funciona sin copiarla.
- [ ] Con stylus: tras «Ver respuesta», escribir la respuesta en el recuadro y «Comprobar» (`repaso_copia_comprobar`); «Borrar» limpia el recuadro y el resultado.
- [ ] Al cerrar una tarjeta (acierto o «Ver respuesta»), «Más sobre esto» abre la explicación del diccionario: significado, «Origen:» si tiene, otros sentidos, formas, ejemplos y «Del diccionario 한국어기초사전». En una palabra nativa, «¿De qué partes se forma?» (con respuestas fijas, «Partes:» con la primera sílaba y el resto como «parte de prueba», que cuadra, así que no sale «dudoso»). Algo que el diccionario no tiene sale con «Según la IA». En la tarjeta siguiente ya no está abierta. «Partes (dudoso)» se prueba en `WordPartsTest`.
- [ ] Ajustes › IA › Explicaciones: «Azure OpenAI», «Gemini» y «Claude», el modelo (gemini-4-hydrogen) y la línea «Ahora explica…» que cambia según lo que esté configurado («Ahora explica Claude (claude-opus-5-5)» con la clave de Claude puesta).
- [ ] Gramática del libro por partes: en el workbook, «Ver» en una gramática como «하도 A/V-아서/어서» (o una sugerencia o tarjeta del repaso con esa gramática). Arriba sale «하도 (extremadamente, excesivamente) + -어서/-아서», sus sentidos, ejemplos con 하도 y -아서 juntos y «Del diccionario 한국어기초사전, por partes»; debajo, la línea y «Según la IA» con la gramática entera (con respuestas fijas, «significado de prueba»). En una gramática que el diccionario tiene entera (-느라고), «Explicar también con IA» (`explicacion_ia`) agrega la de la IA debajo; «Buscar en internet» (`explicacion_internet`) abre Google con la gramática y «문법».
- [ ] Si falla el modelo de las explicaciones: con «Respuestas fijas» apagado y una clave real de Gemini, pon un modelo que no existe («gemini-x») en Explicaciones y abre el repaso rápido. Arriba sale el error, «Reintentar» (`ia_reintentar`) y «Probar con …» (`ia_otro_modelo`) con el siguiente modelo registrado (Azure si está, si no el de corregir). Al probar con otro, la ronda se traduce sin reiniciarse y en Ajustes › IA › Explicaciones sale «Por ahora explica …» con «Volver al elegido». Lo mismo en «Traducir», «Más sobre esto», tocar una palabra, la tarjeta de una sugerencia y tocar una palabra en la conversación.
- [ ] Repaso rápido escribiendo a mano en el recuadro (stylus) y «Comprobar». Lo leído sale en grande bajo «LEÍ» (`repaso_leido`), acierte o no.
- [ ] «Prueba: mal» → «La mía también vale»: dice «Bien.» si no abriste más de una pista, y el resumen la cuenta igual.
- [ ] Repasar todo y «Otra ronda» hasta que no quede nada: dice «Ya repasaste todo lo que tocaba hoy», no «importa tu lista».
- [ ] En Gramática, abrir un ítem y girar el celular: sigue abierto, y lo escrito en el buscador sigue.

### Workbook

- [ ] Foto desde la galería: sube una imagen al emulador y avisa al sistema que existe; luego elígela.
  ```bash
  adb push foto.jpg /sdcard/Pictures/
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/foto.jpg
  ```
- [ ] Con respuestas fijas: dos ejercicios con pistas, vocabulario y gramática (★ la de la lección); elegir cuáles entran a tu lista.
- [ ] Foto de las respuestas: el primero «corregir», el segundo «más natural», el resto «bien».
- [ ] Mientras lee, dice con qué modelo («Leyendo la página con gemini-4-hydrogen…»).
- [ ] Salir mientras lee (atrás) no pierde la respuesta: si vuelves antes, sigue «Leyendo la página…» con los botones apagados; si vuelves
  después, están las pistas, o el motivo del fallo con «Reintentar». Con respuestas fijas contesta al instante: a mano, con una clave real.
- [ ] «Gramática que practicas» › «Cambiar»: marcar dos (las recientes o con el buscador) → el título dice «GRAMÁTICAS QUE PRACTICAS» y
  «Pedir pistas otra vez con estas gramáticas». Con respuestas fijas, las dos salen con ★ en la gramática de la página. «Detectar en la
  página» las quita. Al abrir otra página nueva vienen elegidas las mismas.
- [ ] «Tarjetas para Anki» › «Agregar» una palabra de un ejemplo (con respuestas fijas, 청소하다 de «주말에 청소하느라고 바빴어요.»):
  entra marcada, con su oración resaltada, la traducción del ejemplo y «test meaning» como significado en inglés. 청소한 entra como
  청소하다. Al volver a abrir la página sigue ahí.
- [ ] En un chat (la prueba automática `hacerLaPaginaEnUnChatYTraerElResumen` recorre lo mismo): «Nueva página» sin foto › «Copiar prompt
  para empezar» → «Prompt copiado». Atrás: la página sigue en la lista, «en un chat · falta traer el resumen». Al volver, «Copiar prompt
  de resumen» y, sin copiar nada más, «Pegar del portapapeles» → «Eso es el prompt, no la respuesta». Con la respuesta de verdad: los
  ejercicios corregidos, «REPASADO · N» y «Tarjetas para Anki», sin pedir foto. Con Gemini de verdad se prueba en tu celular: que vaya de
  uno en uno, que no dé la respuesta y que el resumen traiga todos los ejercicios. En una página combinada, que proponga qué
  gramáticas encajan sin decir cuál va; en una de una sola gramática, que no la repita como pista.
- [ ] Claude: en la versión de prueba con respuestas fijas aparece «Claude» en «Revisar con» del workbook y en el diálogo de «Revisar»
  del diario; pedir pistas con Claude dice «Leyendo la página con Claude…» y llegan las respuestas fijas. Ajustes › IA › Claude: clave,
  modelo para revisar (claude-opus-5-5), «Cuánto piensa», límite y «Probar conexión». Con una clave real se prueba en tu celular.
- [ ] Si la IA falla: en Ajustes › IA apaga «Respuestas fijas» y pega una clave de Gemini inventada; «Pedir pistas» falla con el
  motivo, «Reintentar» y «Probar con gemini-helium». Vuelve a prender las respuestas fijas al terminar.
- [ ] Tocar una palabra coreana de un ejemplo, de «Ver respuesta» o de la revisión: el diccionario, con «Desglosar la oración».
  «Ver» en una gramática de la página, tocar una pista o una palabra del «Vocabulario de la página»: cómo se usa (con «Escuchar»).
- [ ] «Practicar correcciones» después de revisar: dos prácticas (la corrección y la más natural), «Escuchar» lee la oración y
  «Decir» pide el micrófono la primera vez. En el emulador no suele haber reconocimiento de voz: lo dice en la tarjeta.
  «Terminar» → «Dijiste bien N de 2» y al volver, «Última vez: N de 2» (solo si dijiste alguna bien).
- [ ] Kiwi en la revisión: con Kiwi bajado (Ajustes › Escritura), al revisar dice «Kiwi encontró N palabras de tu lista…» si
  usaste bien palabras de tu lista que la IA no nombró. Se prueba en `WorkbookPracticeTest`.
- [ ] «Tarjetas para Anki» sin AnkiDroid: dice que lo instales y no ofrece enviar.
- [ ] Con AnkiDroid instalado en el emulador (el APK de sus releases en GitHub; ábrelo una vez para que cree su colección):
  «Permitir acceso a AnkiDroid» → el permiso de Android → aparece «Enviar N a Anki». Las palabras traen su oración con la palabra
  resaltada, «noun · 1급» y los dos significados; antes de revisar dice que tus respuestas se suman después; al revisar, tus
  respuestas corregidas aparecen marcadas. «Ejemplos de las pistas (N)» abre los ejemplos, sin marcar.
- [ ] La primera vez, AnkiDroid no tiene los tipos de nota de Maru: sale «Falta el formato de Maru en AnkiDroid» → «Crearlo y enviar».
  En AnkiDroid, el mazo `Coreano::<nivel>::Words` tiene las palabras con el formato de Maru (resaltado azul, significado en inglés y
  en español) y `::Sentences` las oraciones con «Grammar & conjugations» y la lista de palabras. Con respuestas fijas el audio es
  de la voz del celular (si el emulador no tiene voz coreana, van sin audio y lo dice).
- [ ] Lo mismo en Estudio › «Vocabulario» › una palabra › «Mandar a Anki»: sin los tipos de Maru sale el mismo cuadro y no crea nada
  hasta «Crearlo y enviar». AnkiDroid guarda su colección en `/sdcard/AnkiDroid`: borrar los datos de la app no la quita.
- [ ] Salir de la página a mitad de «Enviar N a Anki»: sigue, y al volver dice «Listo…» y las tarjetas están «ya en Anki».
- [ ] Una respuesta modelo con varias partes (① … ④, o «→ …» copiada del ejemplo) sale como una tarjeta por oración, sin el
  número ni la flecha y cada una con su traducción. Las respuestas fijas no traen partes: se prueba en `SentencePartsTest`.
- [ ] Sin el analizador (Ajustes › Escritura), debajo de «Oraciones» sale el aviso `sin_analizador`; con él, no. Qué significado lleva
  cada palabra se prueba en `WordSenseTest`, `SentenceBreakdownTest` y `AnkiCardsTest`.
- [ ] Una gramática impresa que no está en el diccionario (-느라구 por -느라고) lleva «No en dicc.» en «Gramática de la página», con el aviso de
  mirarla en el libro; la de la lección (★) sigue marcada. En «Repasado», una nueva así dice «no en dicc.». Las respuestas fijas no traen
  ninguna: hace falta guardar una sesión con esas pistas desde una prueba.
- [ ] Una palabra cuyo significado no tiene el diccionario (정 en «약을 두 정 먹었어요») sale con «…», según la IA, en rojo. «Editar» ›
  «Significado en español» lo cambia y el aviso se va. Las respuestas fijas no traen ninguna: hace falta una página real, o guardar
  una sesión con esas pistas desde una prueba.
- [ ] Una palabra que AnkiDroid ya tiene con otro significado sale sin marcar, con «En Anki la tienes como «…»» y los botones «Agregar a
  mi tarjeta» y «Hacer otra tarjeta». El primero suma el significado, su oración y su audio detrás de la tarjeta, sin cambiar lo
  demás; con el segundo, las dos muestran su oración por delante. Después queda «ya en Anki». Cuándo sale cada uno se prueba en
  `CardMeaningsTest`.
- [ ] Español corregido (D-31): al tocar 만났어요 sale primero «encontrarse con alguien, verse», y 배고프다 dice «tener hambre». Una palabra
  que AnkiDroid ya tiene con el texto de antes (배고프다 «hambriento») sale «ya en Anki», sin «Agregar a mi tarjeta». Toda la lista se
  prueba en `SpanishFixesTest`.
- [ ] Verbos y sustantivos (D-32): al tocar 탔어요 en «버스를 탔어요», el uso dice «Transitivo e intransitivo · N에 o N을/를 타다». 리 en «그럴
  리가 없어요» dice «posibilidad, razón». Agregar 외할머니 a Estudio guarda «abuela materna». Sin el analizador («Quitar» en Ajustes ›
  Escritura), 들어요 en «마음에 들어요» trae primero 들다, «Elegida por la oración».
- [ ] «+ Agregar oración a Anki» (`workbook_agregar_oracion` en la lista, y al final de la página): abre «Agregar oraciones» con el workbook
  y la unidad en «De dónde es».
- [ ] Volver a abrir la página: lo mandado sale «ya en Anki» y no se puede volver a mandar. «Cambiar» los mazos se recuerda en la
  página siguiente.
- [ ] Una página leída antes de las tarjetas (sin "en"/"o" en las pistas ni "tr" en la revisión; las respuestas fijas siempre los
  traen, así que solo se ve con páginas viejas) avisa que le falta el inglés, con «Pedir pistas otra vez» y «Revisar otra vez».
  La condición se prueba en `AnkiCardsTest`.

### Ajustes

- [ ] Cada grupo abre solo lo suyo: General, Escritura, IA, Escenas, Hablar y escuchar, y Copia y actualizaciones.
- [ ] «Buscar actualización» en la versión de prueba dice que no se actualiza sola, sin descargar nada.
- [ ] «Forzar un cierre» → al abrir, el aviso con «Copiar detalle» (pegar en algún campo para ver el texto) y «Descartar».

### Copia de seguridad (nunca probado de punta a punta)

- [ ] «Exportar copia» a un archivo, borrar con `pm clear`, «Importar copia» de ese archivo: vuelven páginas, tinta, listas, dibujos y ajustes.
- [ ] Después de importar, «Deshacer la última importación» vuelve a los datos de antes, y lo que había al deshacer queda en «Copia antes de actualizar» como «Dentro de la app: deshacer-…», con «Restaurar».
- [ ] Las fotos del workbook siguen después de importar.
- [ ] «Copia antes de actualizar» › «Elegir carpeta» (Ajustes › Copia y actualizaciones): la carpeta queda elegida, y «Cambiar carpeta» y «Quitar carpeta» funcionan.
- [ ] La copia en esa carpeta se crea al instalar una actualización: solo se puede probar en tu app de verdad, con una actualización real. Revisa que el archivo aparezca.

### Solo en el celular de verdad

Esto no se puede probar en el emulador:

- [ ] «Solo el S Pen dibuja» con la palma apoyada: la palma no deja rayas.
- [ ] Batería: una hora de escena viva y de escritura; mirar el consumo en Ajustes de Android.
- [ ] Hablar y escuchar con Gemini real, con la pantalla apagada y con audífonos Bluetooth.
- [ ] Dibujos de Claude al revisar una escena (con clave de Claude).

## En la PC (escritorio)

Diario, Escenas y Estudio son el mismo código que en el celular (`shared/src/diaryUi`), así que la lista
de arriba vale también aquí. Lo propio de la PC:

```bash
# Las pruebas de la ventana (usan su propia carpeta de datos, no la tuya) y las capturas en desktopApp/build/screens
./gradlew :desktopApp:test

# Armar la app: desktopApp/build/compose/binaries/main/app/KoreanDiary/KoreanDiary.exe
./gradlew :desktopApp:createDistributable
```

La app guarda todo en `%APPDATA%\KoreanDiary`. Para abrirla con datos aparte (sin tocar tu diario de la
PC), en PowerShell: `$env:JAVA_TOOL_OPTIONS = "-Dkoreandiary.dataDir=C:\otra\carpeta"` y después el `.exe`.
En Ajustes › IA, «Usar respuestas fijas de prueba» hace lo mismo que la versión de prueba del celular.

- [ ] Inicio: «Nueva página», «Escenas», «Estudio», «Ajustes» y «?».
- [ ] Estudio: las cinco pestañas en una columna centrada. «Importar» › «Elegir archivo TXT» abre el diálogo de Windows (lee los TXT del Bloc de notas, en UTF-8 o UTF-16); «Copiar prompt de importación» deja el prompt en el portapapeles.
- [ ] «Oración para Anki»: MP3, M4A, WMA, WAV y FLAC con el convertidor de Windows; un OGG dice que pruebes con otro formato. Una foto
  acostada de un celular se endereza. `DesktopMiningTest` prueba el MP3 y la foto. **No pulses «Enviar» con tu Anki abierto** si solo
  estás probando: usa otro perfil.
- [ ] Estudio con Anki abierto en **otro perfil** (uno de prueba, con pocas palabras): «Actualizar Anki» dice qué perfil está abierto, la
  lista queda igual y sale «Usar lo que hay en Anki» (`estudio_anki_usar_otra`), que sí la cambia; «Mandar a Anki» tampoco manda nada.
  Al volver a tu perfil, «Actualizar Anki» la lee como siempre. El resto se prueba en `AnkiProfileTest`, con un AnkiConnect de mentira.
- [ ] «Chat externo» con Anki abierto (en un perfil de prueba: escribe en tus tarjetas): una palabra que ya tienes con otro significado
  trae «Agregar a mi tarjeta» y «Hacer otra tarjeta», como en el workbook del celular. Lo que escriben se prueba en `AnkiMeaningsTest`.
  Si Anki rechaza una tarjeta, entran las demás y el mensaje dice cuál no: se prueba en `AnkiConnectClientTest`.
- [ ] Salir de la pantalla a mitad de un envío (chat externo o el detalle de una palabra): sigue, y al volver dice cómo terminó. Con
  Anki abierto en la pantalla de perfiles, el mensaje pide abrir tu perfil. El resto se prueba en `AnkiSendsTest` y `AnkiBatchTest`.
- [ ] «Traer N de Anki» con palabras de Evita, que solo tienen inglés: entran con los dos idiomas («hermano menor [younger
  sibling]»). Qué español lleva cada una se prueba en `BothMeaningsTest`.
- [ ] «Agregar el español a N» en «Resumen» (en la PC, con las de Evita): la lista dice cómo queda cada palabra, una desmarcada
  no cambia, y el celular las recibe por Drive. Los demás detalles de las tarjetas se prueban en `CardDetailsTest`.
- [ ] En «Teclado» de la página, «¿Esto es lo que escribiste?» y «Pega la respuesta del chat», un clic fuera del cuadro no lo cierra ni borra lo escrito.
- [ ] Repaso rápido: responder en el recuadro con el lápiz o el ratón y «Comprobar» (Windows lee la letra; hace falta «Escritura a mano» del idioma coreano), o con «Teclado». La rueda del ratón sobre el recuadro no mueve lo escrito. «Escuchar» usa la voz coreana de Windows; si no está instalada, lo dice.
- [ ] «Prueba de vocabulario» hasta «Listo»; cerrar la app y abrirla: «Tu nivel» sigue mostrando el resultado.
- [ ] Cerrar la ventana mientras Estudio carga la lista: la app termina sin error, y al abrirla otra vez está todo. Con más carga se prueba
  en `CloseDatabaseTest`.
- [ ] Ajustes: los grupos General, Escritura, IA y Escenas en una página; «Guardar ajustes».
- [ ] Actualizaciones (`DesktopUpdaterTest` prueba el script de verdad): para el camino entero, arma dos versiones
  (`GITHUB_RUN_NUMBER=900` y `=901` antes de `:desktopApp:createDistributable`), comprime la 901 como
  `KoreanDiary-windows.zip` (con la carpeta `KoreanDiary` adentro) junto a un `version.json` con su SHA-256, y abre la 900 con
  `$env:JAVA_TOOL_OPTIONS = "-Dkoreandiary.dataDir=C:\otra\carpeta -Dkoreandiary.updateUrl=file:///…/version.json"`. El inicio
  dice «Hay una versión nueva» y «Actualizar y reiniciar» la cierra y la vuelve a abrir como 901 (Ajustes › Actualizaciones
  dice «Esta versión: 1.0.901»). Con `-Dkoreandiary.autoUpdate=true` lo hace sin tocar el botón; `update\actualizar.log`
  termina en «Actualizada.». Probado así el 2026-12-01.

### Sincronización con Drive (solo con la cuenta de Jorge)

No se puede probar sin el proyecto de Google de Jorge (los dos clientes OAuth del `README.md`); la lógica
se prueba en `DriveStudyTest` y `DriveHttpTest`. Con los dos equipos conectados a la misma cuenta:

- [ ] En la PC, Ajustes › «Conectar con Google»: abre el navegador, y al volver dice «Última sincronización · …». Estudio muestra la lista y el nivel del celular.
- [ ] Un «Repaso rápido» en el celular → «Sincronizar ahora» en los dos → en Estudio de la PC esa palabra muestra «Usada N veces» y la misma fecha de repaso. Y al revés.
- [ ] «Prueba de vocabulario» en un equipo → en el otro, «Tu nivel» muestra «Por la prueba de vocabulario: nivel N» y «Para agregar › Vocabulario» trae las que no conociste.
- [ ] Cambiar el nivel en Ajustes de un equipo → cambia en el otro.
- [ ] «Corregir», «Quitar de mi lista», «Agregar» y «Ya lo sé» en un equipo → igual en el otro. «Tus oraciones» no viaja: sale de las páginas de cada equipo.
- [ ] Con la PC sin internet, repasar; al volver la conexión, «Cambios pendientes de enviar» baja a cero.

## Notas para Claude Code

- Lee `CLAUDE.md` y `docs/ARCHITECTURE.md` antes de tocar código.
- En las pruebas de la ventana de la PC, `performScrollTo()` necesita el reloj automático: con `mainClock.autoAdvance = false` no termina nunca (la animación de desplazamiento no avanza) y la prueba se queda sin memoria.
- Para probar, instala siempre `:app:installDebug` (la versión de prueba). Para cambiar el código, sigue las reglas de `CLAUDE.md`: rama, PR y las dos compilaciones de GitHub Actions en verde.
- Si algo falla, anota los pasos exactos, la captura y el logcat, y propón el arreglo en una rama aparte.
