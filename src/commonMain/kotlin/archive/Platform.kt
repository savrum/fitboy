package archive

import io.ktor.client.HttpClient

/** Platform HTTP client (OkHttp on desktop JVM). */
expect fun createHttpClient(): HttpClient

/** Simple local persistence for settings (TorBox key, JDownloader URL, install folder). */
expect fun loadSetting(key: String, default: String = ""): String

expect fun saveSetting(key: String, value: String)

/** API key from TORBOX_API_KEY env var takes precedence over the saved setting. */
expect fun loadApiKey(): String

expect fun saveApiKey(value: String)

expect fun openInBrowser(url: String)

expect fun copyToClipboard(text: String)

expect fun pickFile(title: String): String?

expect fun pickDirectory(title: String): String?

expect fun directoryExists(path: String): Boolean

expect fun createDirectory(path: String): Boolean

expect fun normalizeDirectory(path: String): String

expect fun revealPath(path: String)

expect fun isSilentInstallSupported(): Boolean

/** Preview of the exact command that [runSilentInstall] will execute. */
expect fun silentInstallCommandPreview(installerPath: String, installDir: String, kind: InstallerKind): String

/** Runs a repack installer unattended on the current OS (Windows only). */
expect fun runSilentInstall(installerPath: String, installDir: String, kind: InstallerKind): InstallResult

/** Expected asset name for this OS in GitHub releases. */
expect fun updateAssetName(): String

/** Downloads a release asset and applies the update (self-restarting on Windows portable). */
expect suspend fun downloadAndInstallUpdate(
    assetUrl: String,
    assetName: String,
    onProgress: (Int) -> Unit,
): String
