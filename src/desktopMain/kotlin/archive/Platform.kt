package archive

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess
import java.util.Properties
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

internal const val USER_AGENT =
    "Mozilla/5.0 (compatible; FitGirlArchive/1.0; +personal-offline-archival)"

private val configDir: File get() = File(System.getProperty("user.home"), ".fitgirl-archive")
private val settingsFile: File get() = File(configDir, "settings.properties")
private val legacyApiKeyFile: File get() = File(configDir, "api-key.txt")

private fun readSettings(): Properties = Properties().apply {
    if (settingsFile.exists()) settingsFile.inputStream().use { load(it) }
}

@Synchronized
private fun writeSettings(block: Properties.() -> Unit) {
    val props = readSettings()
    props.block()
    configDir.mkdirs()
    settingsFile.outputStream().use { props.store(it, "FitGirl Archive local settings") }
}

actual fun loadSetting(key: String, default: String): String =
    readSettings().getProperty(key, default)

actual fun saveSetting(key: String, value: String) {
    writeSettings { setProperty(key, value) }
}

actual fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true; isLenient = true })
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
    }
    defaultRequest {
        header(HttpHeaders.UserAgent, USER_AGENT)
    }
}

actual fun loadApiKey(): String {
    System.getenv("TORBOX_API_KEY")?.takeIf { it.isNotBlank() }?.let { return it }
    return loadSetting("apiKey").ifBlank {
        legacyApiKeyFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
    }
}

actual fun saveApiKey(value: String) = saveSetting("apiKey", value.trim())

actual fun openInBrowser(url: String) {
    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
        error("This platform does not support opening a browser automatically: $url")
    }
    Desktop.getDesktop().browse(URI(url))
}

actual fun copyToClipboard(text: String) {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
}

private fun <T> onEdt(block: () -> T): T {
    if (SwingUtilities.isEventDispatchThread()) return block()
    val holder = arrayOfNulls<Any>(1)
    SwingUtilities.invokeAndWait { holder[0] = block() }
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T
}

actual fun pickFile(title: String): String? = onEdt {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.FILES_ONLY
    }
    chooser.showOpenDialog(null).takeIf { it == JFileChooser.APPROVE_OPTION }
        ?.let { chooser.selectedFile.absolutePath }
}

actual fun pickDirectory(title: String): String? = onEdt {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    chooser.showOpenDialog(null).takeIf { it == JFileChooser.APPROVE_OPTION }
        ?.let { chooser.selectedFile.absolutePath }
}

actual fun directoryExists(path: String): Boolean =
    path.isNotBlank() && File(path).takeIf { it.exists() }?.isDirectory == true

actual fun createDirectory(path: String): Boolean =
    path.isNotBlank() && runCatching { File(path).mkdirs() }.getOrDefault(false)

actual fun normalizeDirectory(path: String): String =
    File(path).absoluteFile.normalize().path

actual fun revealPath(path: String) {
    val os = System.getProperty("os.name").lowercase()
    val command = when {
        os.contains("win") -> arrayOf("cmd.exe", "/c", "start", "", path)
        os.contains("mac") -> arrayOf("open", path)
        else -> arrayOf("xdg-open", path)
    }
    ProcessBuilder(*command).start()
}

actual fun isSilentInstallSupported(): Boolean =
    System.getProperty("os.name").lowercase().contains("win")

private fun buildSilentInstallCommand(installerPath: String, installDir: String, kind: InstallerKind): String {
    val installer = File(installerPath)
    val targetDir = File(installDir.ifBlank { installer.parentFile?.absolutePath ?: "." })
    val logFile = File(configDir, "${installer.nameWithoutExtension}-install.log")
    return when (kind) {
        InstallerKind.INNO_SETUP ->
            "\"${installer.absolutePath}\" /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- " +
                "/DIR=\"${targetDir.absolutePath}\" /LOG=\"${logFile.absolutePath}\""
        InstallerKind.NSIS ->
            "\"${installer.absolutePath}\" /S /D=${targetDir.absolutePath}"
    }
}

actual fun silentInstallCommandPreview(installerPath: String, installDir: String, kind: InstallerKind): String =
    buildSilentInstallCommand(installerPath.ifBlank { "setup.exe" }, installDir.ifBlank { "C:\\Games" }, kind)

private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")
private fun isMac(): Boolean = System.getProperty("os.name").lowercase().contains("mac")

actual fun updateAssetName(): String = when {
    isWindows() -> "FitGirlArchive-windows-portable.zip"
    isMac() -> "FitGirlArchive-macos.dmg"
    else -> "FitGirlArchive-linux.deb"
}

/** Locates the portable Windows app root (the folder containing FitGirlArchive.exe). */
private fun portableAppRoot(): File? {
    val codeSource = runCatching {
        File(archive.ArchiveViewModel::class.java.protectionDomain.codeSource.location.toURI())
    }.getOrNull() ?: return null
    var dir: File? = codeSource.parentFile
    repeat(5) {
        val current = dir ?: return null
        if (File(current, "FitGirlArchive.exe").isFile) return current
        dir = current.parentFile
    }
    return null
}

private fun installWindowsPortable(zip: File): String {
    val root = portableAppRoot()
        ?: return "Downloaded ${zip.name} to ${zip.absolutePath}. Extract it over your app folder and restart (self-update requires the portable build)."
    val staging = File(root, ".update-new").apply {
        deleteRecursively()
        mkdirs()
    }
    ZipInputStream(zip.inputStream()).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
            val out = File(staging, entry.name)
            if (entry.isDirectory) out.mkdirs()
            else {
                out.parentFile.mkdirs()
                FileOutputStream(out).use { zis.copyTo(it) }
            }
            zis.closeEntry()
            entry = zis.nextEntry
        }
    }
    if (!File(staging, "FitGirlArchive.exe").isFile) {
        return "Update archive did not contain FitGirlArchive.exe"
    }
    val pid = ProcessHandle.current().pid()
    val script = File(configDir, "apply-update.cmd")
    script.writeText(buildString {
        appendLine("@echo off")
        appendLine("setlocal")
        appendLine(":wait")
        appendLine("tasklist /FI \"PID eq $pid\" | find \"$pid\" >nul")
        appendLine("if not errorlevel 1 (timeout /t 1 /nobreak >nul & goto wait)")
        appendLine("timeout /t 1 /nobreak >nul")
        appendLine("xcopy /E /Y /I /Q \"${staging.absolutePath}\\*\" \"${root.absolutePath}\"")
        appendLine("rmdir /S /Q \"${staging.absolutePath}\"")
        appendLine("start \"\" \"${File(root, "FitGirlArchive.exe").absolutePath}\"")
        appendLine("del /Q \"%~f0\"")
    })
    ProcessBuilder("cmd.exe", "/c", "start", "", "\"${script.absolutePath}\"").start()
    exitProcess(0)
}

actual suspend fun downloadAndInstallUpdate(
    assetUrl: String,
    assetName: String,
    onProgress: (Int) -> Unit,
): String = withContext(Dispatchers.IO) {
    val dir = File(configDir, "updates").apply { mkdirs() }
    val target = File(dir, assetName)
    URI(assetUrl).toURL().openStream().use { input ->
        FileOutputStream(target).use { out ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
                total += count
                onProgress((total / (1024 * 1024)).toInt())
            }
        }
    }
    when {
        isWindows() && assetName.endsWith(".zip") -> installWindowsPortable(target)
        isMac() && assetName.endsWith(".dmg") -> {
            ProcessBuilder("open", target.absolutePath).start()
            "Downloaded $assetName and opened the disk image — drag FitGirlArchive to Applications and restart."
        }
        else -> "Downloaded update to ${target.absolutePath}"
    }
}

actual fun runSilentInstall(installerPath: String, installDir: String, kind: InstallerKind): InstallResult {
    if (!isSilentInstallSupported()) {
        return InstallResult(false, "Silent install is only supported on Windows")
    }
    val installer = File(installerPath)
    if (!installer.isFile) return InstallResult(false, "Installer not found: $installerPath")

    File(installDir.ifBlank { installer.parentFile?.absolutePath ?: "." }).mkdirs()
    configDir.mkdirs()
    val command = buildSilentInstallCommand(installerPath, installDir, kind)
    return try {
        val process = ProcessBuilder("cmd.exe", "/c", command)
            .directory(installer.parentFile)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().useLines { it.toList().takeLast(25).joinToString("\n") }
        val code = process.waitFor()
        val logName = File(configDir, "${installer.nameWithoutExtension}-install.log").name
        val detail = if (code == 0) {
            "Installer finished successfully (log: $logName)"
        } else {
            "Installer exited with code $code${if (output.isNotBlank()) "\n${output.take(600)}" else ""}"
        }
        InstallResult(code == 0, detail, code)
    } catch (e: Exception) {
        InstallResult(false, "Could not start installer: ${e.message}")
    }
}
