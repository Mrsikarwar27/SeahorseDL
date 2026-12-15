package com.seahorsedl.app.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.seahorsedl.app.BuildConfig
import com.seahorsedl.app.data.datastore.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

data class AppUpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long
)

/**
 * Single shared update state. The popup, the About status line and the
 * "Check for updates" button all read this one state.
 */
data class AppUpdateState(
    val installedVersionName: String = BuildConfig.VERSION_NAME,
    val installedVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    val availableUpdate: AppUpdateInfo? = null,
    val popupVisible: Boolean = false,
    val checking: Boolean = false
)

data class ApkDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

/**
 * Checks the single SeahorseDL GitHub release endpoint and downloads the attached
 * APK. No third-party update library and no tracking.
 */
@Singleton
class UpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository
) {

    private data class ReleaseInfo(
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkSizeBytes: Long
    )

    private val checkMutex = Mutex()

    @Volatile
    private var checkedThisLaunch = false
    private var launchResult: AppUpdateInfo? = null

    @Volatile
    private var sessionSuppressedVersion: String? = null

    private val _updateState = MutableStateFlow(
        AppUpdateState(
            installedVersionName = installedVersionName(),
            installedVersionCode = installedVersionCode()
        )
    )

    /** One shared state for the popup, the About status line and the check button. */
    val updateState: StateFlow<AppUpdateState> = _updateState.asStateFlow()

    init {
        // Remove any APK downloaded in a previous session. A finished install is
        // already done by now, so the old file is no longer needed.
        cleanupDownloadedApks()
    }

    private fun cleanupDownloadedApks() {
        runCatching {
            File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * Checks at most once per app launch. The last result is cached for six hours.
     * The mutex makes the check single-flight so two callers never run it together.
     */
    suspend fun checkForUpdate(): Result<AppUpdateInfo?> = runCatching {
        checkMutex.withLock { checkForUpdateLocked(force = false) }
    }

    /**
     * Manual check from Settings. Always asks GitHub for the latest release and
     * ignores the cache and the 24h snooze. The version comparison still applies,
     * so an up-to-date install never gets an update sheet.
     */
    suspend fun checkForUpdateNow(): Result<AppUpdateInfo?> = runCatching {
        checkMutex.withLock { checkForUpdateLocked(force = true) }
    }

    private suspend fun checkForUpdateLocked(force: Boolean): AppUpdateInfo? {
        if (!force && checkedThisLaunch) return launchResult

        _updateState.update { it.copy(checking = true) }
        try {
            val installed = installedVersionName()
            val settings = settingsRepository.current()
            val now = System.currentTimeMillis()

            val cacheFresh = !force && settings.lastAppUpdateCheck > 0L &&
                now - settings.lastAppUpdateCheck < CACHE_TTL_MILLIS &&
                settings.cachedUpdateVersion != null

            val release: ReleaseInfo? = if (cacheFresh) {
                ReleaseInfo(
                    version = settings.cachedUpdateVersion.orEmpty(),
                    notes = settings.cachedUpdateNotes.orEmpty(),
                    apkUrl = settings.cachedUpdateApkUrl.orEmpty(),
                    apkSizeBytes = settings.cachedUpdateSize
                )
            } else {
                val fetched = fetchLatestRelease()
                if (fetched != null) {
                    settingsRepository.setLastAppUpdateCheck(now)
                    settingsRepository.setCachedUpdate(
                        version = fetched.version,
                        notes = fetched.notes,
                        apkUrl = fetched.apkUrl,
                        sizeBytes = fetched.apkSizeBytes
                    )
                }
                fetched
            }

            val comparison = release?.let { compareVersions(it.version, installed) }
            val newerInfo = if (release != null && comparison != null && comparison > 0) {
                AppUpdateInfo(
                    versionName = release.version,
                    releaseNotes = release.notes,
                    apkUrl = release.apkUrl,
                    apkSizeBytes = release.apkSizeBytes
                )
            } else {
                null
            }
            var decision: AppUpdateInfo? = null
            var reason = "no release or prerelease"

            if (release == null) {
                reason = "no release or prerelease"
            } else if (newerInfo == null) {
                reason = "installed is up to date"
            } else if (!force && sessionSuppressedVersion == release.version) {
                reason = "suppressed this session"
            } else if (!force && isSnoozed(release.version, settings.dismissedUpdateVersion, settings.dismissedUpdateAt, now)) {
                reason = "snoozed for 24h"
            } else if (release.apkUrl.isBlank()) {
                reason = "release has no APK asset"
            } else {
                decision = newerInfo
                reason = "popup shown"
            }

            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "installed=$installed latestTag=${release?.version} comparison=$comparison " +
                        "decision=${if (decision != null) "show" else "suppress"} reason=$reason"
                )
            }

            _updateState.update { current ->
                current.copy(
                    checking = false,
                    availableUpdate = newerInfo,
                    popupVisible = if (decision != null) {
                        true
                    } else {
                        current.popupVisible && newerInfo != null
                    }
                )
            }
            launchResult = decision
            checkedThisLaunch = true
            return decision
        } catch (t: Throwable) {
            _updateState.update { it.copy(checking = false) }
            throw t
        }
    }

    /** Snoozes a version for 24 hours and suppresses it for the rest of this session. */
    suspend fun snoozeVersion(version: String) {
        sessionSuppressedVersion = version
        launchResult = null
        _updateState.update { it.copy(popupVisible = false) }
        runCatching {
            settingsRepository.setDismissedUpdate(version, System.currentTimeMillis())
        }
    }

    private fun isSnoozed(
        latest: String,
        dismissedVersion: String?,
        dismissedAt: Long,
        now: Long
    ): Boolean {
        if (dismissedVersion == null || dismissedAt <= 0L) return false
        if (compareVersions(latest, dismissedVersion) > 0) return false
        return now - dismissedAt < SNOOZE_MILLIS
    }

    private suspend fun fetchLatestRelease(): ReleaseInfo? = withContext(Dispatchers.IO) {
        val connection = (URL(RELEASES_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "SeahorseDL/${BuildConfig.VERSION_NAME}")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                error("Update check failed (HTTP $code)")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val root = Json.parseToJsonElement(body).jsonObject

            // Drafts and pre-releases never trigger the update popup.
            if (root.bool("prerelease") == true || root.bool("draft") == true) {
                return@withContext null
            }

            val tag = root.string("tag_name") ?: return@withContext null
            val latest = tag.trim().removePrefix("v").removePrefix("V")
            if (latest.isBlank()) return@withContext null

            val assets = root["assets"]?.jsonArray ?: return@withContext null
            val apkCandidates = assets.mapNotNull { element ->
                runCatching { element.jsonObject }.getOrNull()
            }.filter { asset ->
                val name = asset.string("name").orEmpty()
                name.endsWith(".apk", ignoreCase = true) &&
                    !name.contains("debug", ignoreCase = true) &&
                    !name.contains("unsigned", ignoreCase = true)
            }
            if (apkCandidates.size > 1) {
                Log.e(
                    TAG,
                    "More than one release APK asset found: " +
                        apkCandidates.mapNotNull { it.string("name") }
                )
            }
            val apk = apkCandidates.firstOrNull()
            val downloadUrl = apk?.string("browser_download_url").orEmpty()
            // Only accept the APK attached to this exact repository's release.
            val safeUrl = if (downloadUrl.startsWith(RELEASE_DOWNLOAD_PREFIX)) downloadUrl else ""

            ReleaseInfo(
                version = latest,
                notes = root.string("body").orEmpty().trim(),
                apkUrl = safeUrl,
                apkSizeBytes = apk?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
            )
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Single source of truth for the installed app version. Both the update check
     * and Settings > About use this value.
     */
    fun installedVersionName(): String {
        val name = runCatching {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME
    }

    fun installedVersionCode(): Long = BuildConfig.VERSION_CODE.toLong()

    /**
     * Downloads the release APK into the cache directory. Re-uses an already
     * downloaded file when it has the expected size.
     */
    suspend fun downloadApk(
        info: AppUpdateInfo,
        onProgress: (ApkDownloadProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Delete any old APK or partial download before starting a new one.
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "SeahorseDL-${info.versionName}.apk")
            val temp = File(dir, "SeahorseDL-${info.versionName}.apk.part")

            val connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "SeahorseDL/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    error("Download failed (HTTP $code)")
                }
                val total = connection.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
                var downloaded = 0L
                connection.inputStream.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(ApkDownloadProgress(downloaded, total))
                        }
                    }
                }
                if (downloaded <= 0L) error("Downloaded APK is empty")
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                onProgress(ApkDownloadProgress(target.length(), target.length()))
                target
            } finally {
                connection.disconnect()
            }
        }
    }

    fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    /** Settings page where the user grants "Install unknown apps" for this app. */
    fun unknownSourcesSettingsIntent(): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }

    fun installIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull

    companion object {
        private const val TAG = "UpdateRepository"
        private const val RELEASES_URL =
            "https://api.github.com/repos/Mrsikarwar27/SeahorseDL/releases/latest"
        private const val RELEASE_DOWNLOAD_PREFIX =
            "https://github.com/Mrsikarwar27/SeahorseDL/releases/download/"
        private const val CACHE_TTL_MILLIS = 6L * 60L * 60L * 1000L
        private const val SNOOZE_MILLIS = 24L * 60L * 60L * 1000L
        private val Json = Json { ignoreUnknownKeys = true }

        /**
         * Compares versions numerically segment by segment, so 1.10.0 > 1.9.0.
         * A leading "v" is stripped before comparison.
         */
        fun compareVersions(a: String, b: String): Int {
            val left = parseVersion(a)
            val right = parseVersion(b)
            val size = maxOf(left.size, right.size)
            for (index in 0 until size) {
                val x = left.getOrElse(index) { 0L }
                val y = right.getOrElse(index) { 0L }
                if (x != y) return if (x > y) 1 else -1
            }
            return 0
        }

        private fun parseVersion(raw: String): List<Long> {
            val clean = raw.trim().removePrefix("v").removePrefix("V")
            return clean.split(Regex("[^0-9]+"))
                .filter { it.isNotBlank() }
                .mapNotNull { it.toLongOrNull() }
        }
    }
}
