# 일기 · Diario coreano con S Pen

App Android para practicar escritura coreana con un diario manuscrito. Escribes con el S Pen, ML Kit lee tu letra, una IA corrige y FSRS (el algoritmo de Anki) decide qué vocabulario y gramática sugerirte.

## Descargar el APK

Cada push a `main` compila un APK en GitHub Actions y lo publica en el release **latest**:

https://github.com/myussu/koreanDiary/releases/tag/latest

Ábrelo desde el celular, descarga `koreandiary.apk` e instálalo (Android pedirá permitir instalar desde el navegador). Todas las compilaciones se firman con el mismo keystore de depuración, así que cada versión se instala encima de la anterior sin borrar tus datos.

### Actualizaciones dentro de la app

Desde la versión 0.1.4 la app se actualiza sola: al abrirla consulta `version.json` del release `latest` y, si hay una compilación más nueva, muestra un aviso en el inicio (también en Ajustes → Actualizaciones). La primera vez pide el permiso “Instalar apps desconocidas”; después, en Android 12 o superior, instala sin más confirmaciones. El APK se verifica con SHA-256 antes de instalarlo.

## Diario, Escenas y Estudio en Windows

Descomprime **KoreanDiary-windows.zip** completo y abre **KoreanDiary.exe** dentro de la carpeta **KoreanDiary**. El programa incluye Java. Tus páginas se guardan en `%APPDATA%\KoreanDiary`, aparte del programa.

Después se actualiza sola (desde la versión que trae este aviso; la primera vez hay que bajar el ZIP a mano): al abrirla, y cada 6 horas mientras está abierta, consulta `version.json` del release `escritorio`. Si hay una compilación más nueva, el inicio muestra «Hay una versión nueva» con **Actualizar y reiniciar**, que la baja, comprueba su SHA-256, cierra la app guardando el diario, reemplaza los archivos del programa y la vuelve a abrir. También está en **Ajustes → Actualizaciones → Buscar actualización**. Tus datos no se tocan, y lo que hayas puesto en la carpeta del programa tampoco.

En **Nueva página** o **Escenas → Nueva escena** puedes escribir con el lápiz, el ratón o **Teclado**. Para que Windows lea tu letra, activa **Escritura a mano** en las opciones del idioma coreano. **Ajustes** permite elegir el proveedor de corrección y descargar el analizador Kiwi. Con **Compartir con un chat** puedes copiar la consulta y pegar la respuesta sin configurar una clave.

**Estudio** es el mismo del celular: tu lista por pestañas (**Resumen**, **Vocabulario**, **Gramática**, **Por revisar** y **Para agregar**), **Tu nivel** con la **Prueba de vocabulario**, **Importar** (un TXT de gramática o la respuesta de un chat) y el **Repaso rápido**, que respondes en el recuadro con el lápiz o el ratón, o con **Teclado**. **Escuchar** usa la voz coreana de Windows, si está instalada.

**Importar copia del celular** trae las páginas manuscritas y los archivos de una copia exportada desde Android. Puedes conectar Drive en una PC nueva o en una donde ya importaste tu copia.

## Sincronizar el estudio con Google Drive

### Registrar KoreanDiary en Google una vez

1. Crea un proyecto **KoreanDiary** y habilita **Google Drive API**. [Crear proyecto](https://console.cloud.google.com/projectcreate) · [Habilitar Drive](https://console.cloud.google.com/apis/library/drive.googleapis.com)
2. En **Google Auth Platform**, configura el nombre KoreanDiary, el correo de soporte y contacto y el público **Externo**. En **Acceso a los datos**, añade el permiso `https://www.googleapis.com/auth/drive.appdata`. En **Público**, pasa la aplicación **a producción** para el uso habitual. Si prefieres probar primero, agrega tu correo a los usuarios de prueba. En ese modo Google caduca el permiso de renovación de Windows a los siete días. [Google Auth Platform](https://console.cloud.google.com/auth/overview) · [Vigencia de los permisos](https://developers.google.com/identity/protocols/oauth2#expiration)
3. En **Clientes**, crea un cliente **Android** con paquete `com.jorge.koreandiary` y SHA‑1 `87:56:93:FC:24:B4:DB:12:44:57:99:77:09:CA:B9:14:FE:82:CD:E2`. En el **mismo proyecto** crea un cliente **Aplicación de escritorio** y descarga su JSON en la PC. [Crear clientes OAuth](https://console.cloud.google.com/auth/clients)

### Conectar los equipos

1. En el celular, actualiza desde **Ajustes → Copia y actualizaciones → Buscar actualización**. Abre **Ajustes → Sincronización → Conectar con Google**, elige tu cuenta y espera a que aparezca **Última sincronización**.
2. En Windows, descarga el ZIP, descomprímelo completo y abre **KoreanDiary/KoreanDiary.exe**. En **Ajustes → Sincronización con Google Drive → Conectar con Google**, selecciona el JSON de escritorio la primera vez y autoriza la misma cuenta en el navegador. [Descargar Windows](https://github.com/myussu/koreanDiary/releases/tag/escritorio)
3. Para comprobarlo, haz un **Repaso rápido** en el celular y abre **Estudio** en la PC (o al revés). Después de sincronizar, ambas apps muestran la misma lista, el mismo nivel y la misma memoria de cada palabra, y comparten la selección del día para el mismo tipo de página. **Sincronizar ahora** permite comprobarlo enseguida.

El estudio se guarda primero en cada equipo. Android también sincroniza en segundo plano cuando el sistema lo permite. Windows sincroniza mientras está abierto (al cambiar algo, cada dos minutos y al volver a su ventana) y, si estaba cerrado, recupera los cambios al abrirlo. Viajan las palabras, gramática, pendientes, niveles de estudio, la prueba de vocabulario, calificaciones, gramática reciente del workbook y sugerencias de cada página. Los textos del diario, la tinta, las imágenes, el audio y las claves de IA permanecen en cada equipo: por eso en Estudio «Tus oraciones» muestra las de las páginas escritas en ese equipo. La copia ZIP sigue disponible para trasladar el diario completo.

## Primeros pasos en la app

1. **Ajustes:** escribe tu perfil y nivel, y pulsa “Descargar modelo de escritura coreana” (unos 20 MB, solo una vez).
2. **Estudio → Importar:** carga tu TXT de gramática (formato `Unit N: patrón | patrón`) o usa el prompt de importación con un chat para vocabulario.
3. **Nueva página:** escribe con el S Pen. Arriba verás las sugerencias. Pulsa **Revisar**, confirma el texto y elige:
   - **Compartir:** manda la imagen y el prompt a Claude o ChatGPT; copia la respuesta y pégala en la app. Gratis.
   - **Gemini:** corrección automática con tu clave gratuita de Google AI Studio.
4. Reescribe las correcciones debajo de la zona sombreada y pulsa **Verificar**.
5. **Estudio → Resumen** (desde el inicio): tu nivel, racha, calendario, memoria FSRS y lo que más te cuesta.
6. **Ajustes → Recordatorio:** aviso diario opcional, solo si ese día aún no escribiste.

## Copia de seguridad

- **Tu copia (la principal): Ajustes → Copia de seguridad → Exportar copia.** Guarda todo en un `.zip` donde elijas (Drive, la computadora): páginas, listas, repaso, workbooks con sus fotos, conversaciones, mascota y ajustes. **Importar copia** lo trae de vuelta en este celular o en otro: reemplaza lo que hay, guarda antes lo que había (se puede deshacer) y reinicia la app.
- **La de Google (la segunda):** la copia automática de Android sigue activa, pero guarda como mucho 25 MB por app; si tus datos pesan más, no guarda nada. La app avisa en el inicio cuando eso pasa. Las fotos del workbook no van a esa copia, para que el resto quepa.
- Las claves de API no viajan en ninguna de las dos: en un celular nuevo hay que volver a pegarlas.

## Datos

Los niveles de vocabulario y gramática vienen del 국립국어원: «2017년 국제 통용 한국어 표준 교육과정 적용 연구(4단계) 어휘, 문법 등급 목록» (rev. 2020-11-17), bajo 공공누리 제1유형 (uso libre con atribución). Detalles en `app/src/main/assets/standard/FUENTE.txt`; se regenera con `tools/build_standard_catalog.py`.

## Stack

Kotlin · Jetpack Compose · Room 3 · ML Kit Digital Ink · FSRS-6 · AGP 9.5 (Kotlin integrado) · Gradle 9.6.

La arquitectura completa está en [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
