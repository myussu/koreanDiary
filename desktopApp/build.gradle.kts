import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Versión de escritorio (Windows) con Compose Multiplatform. La lógica y la base vienen de :shared.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

// En GitHub Actions el número de compilación va en la versión del instalador.
val buildNumber = providers.environmentVariable("GITHUB_RUN_NUMBER").map { it.toInt() }.orElse(1).get()

kotlin.sourceSets.named("main") { kotlin.srcDir(rootProject.file("shared/src/diaryUi/kotlin")) }

dependencies {
    implementation(files("libs/kiwi-java-v${libs.versions.kiwi.get()}-win-x64.jar"))
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.json)
    implementation(libs.jna.platform)
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(libs.jetbrains.compose.runtime)
    implementation(libs.jetbrains.compose.foundation)
    implementation(libs.jetbrains.compose.ui)
    implementation(libs.jetbrains.compose.material3)
    // Dispatchers.Main en escritorio (hilo de Swing).
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(libs.junit)
    testImplementation(libs.jetbrains.compose.ui.test)
}

// El ZIP incluye el reconocedor WinRT. Las llamadas del diario usan stdin/stdout.
val nativeProject = rootProject.file("desktop/prueba-reconocedor")
val nativeTarget = layout.buildDirectory.dir("windows-ink")
val windowsInk = tasks.register<Exec>("windowsInk") {
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
    inputs.dir(nativeProject.resolve("src"))
    inputs.files(nativeProject.resolve("Cargo.toml"), nativeProject.resolve("Cargo.lock"))
    outputs.file(nativeTarget.map { it.file("release/prueba-reconocedor.exe") })
    outputs.file(nativeTarget.map { it.file("release/diario_lapiz.dll") })
    commandLine("cargo", "build", "--release", "--locked", "--manifest-path", nativeProject.resolve("Cargo.toml"),
        "--target-dir", nativeTarget.get().asFile)
}

val drawingIndex = layout.buildDirectory.file("diary-assets/dibujos/index.txt")
val indexDrawings = tasks.register("indexDrawings") {
    val drawings = rootProject.file("app/src/main/assets/dibujos").listFiles { f -> f.extension == "json" }.orEmpty()
    inputs.files(drawings)
    outputs.file(drawingIndex)
    doLast {
        val file = outputs.files.singleFile
        file.parentFile.mkdirs()
        file.writeText(inputs.files.files.map { it.name }.sorted().joinToString("\n"))
    }
}

// El número de compilación también va dentro de la app: con él sabe si hay una versión nueva (DesktopUpdater).
val versionFile = layout.buildDirectory.file("diary-assets/version.txt")
val writeVersion = tasks.register("writeVersion") {
    inputs.property("buildNumber", buildNumber.toString())
    outputs.file(versionFile)
    // Sin variables del script dentro de doLast: la caché de configuración no las admite.
    doLast {
        val file = outputs.files.singleFile
        file.parentFile.mkdirs()
        file.writeText(inputs.properties.getValue("buildNumber").toString())
    }
}

tasks.processResources {
    dependsOn(windowsInk, indexDrawings, writeVersion)
    from(versionFile)
    from(nativeTarget.map { it.file("release/prueba-reconocedor.exe") }) {
        into("nativo")
        rename { "tinta-windows.exe" }
    }
    from(nativeTarget.map { it.file("release/diario_lapiz.dll") }) { into("nativo") }
    from(rootProject.file("app/src/main/assets")) { include("dictionary/**", "standard/**", "dibujos/**") }
    from(drawingIndex) { into("dibujos") }
}

// La prueba de humo usa su propia carpeta de datos y deja capturas de la ventana en build/screens.
tasks.test {
    val data = layout.buildDirectory.dir("test-data").get().asFile
    val screens = layout.buildDirectory.dir("screens").get().asFile
    systemProperty("koreandiary.dataDir", data.absolutePath)
    systemProperty("koreandiary.screens", screens.absolutePath)
    // Las pruebas de la ventana no buscan actualizaciones en GitHub.
    systemProperty("koreandiary.updateUrl", "off")
    // Las capturas son salida de la tarea: si Gradle reusa los tests de la caché (el mismo commit ya
    // se probó en la rama), también las restaura y el release no queda sin ellas.
    outputs.dir(screens)
    doFirst { data.deleteRecursively() }
    testLogging { events("passed", "skipped", "failed") }
}

compose.desktop {
    application {
        mainClass = "com.jorge.koreandiary.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "KoreanDiary"
            // MSI exige MAYOR.MENOR.COMPILACIÓN con MAYOR > 0.
            packageVersion = "1.0.$buildNumber"
            description = "Diario coreano escrito a mano"
            vendor = "Jorge"
            // Mientras se prueba: la JRE completa evita módulos faltantes (pesa más).
            includeAllModules = true
            windows {
                menuGroup = "Korean Diary"
                // Fijo: así un MSI nuevo actualiza al anterior en vez de instalarse al lado.
                upgradeUuid = "6f1b0c55-2a8e-4f3b-9d3e-5c1a7e0b9a41"
                shortcut = true
                perUserInstall = true
            }
        }
    }
}
