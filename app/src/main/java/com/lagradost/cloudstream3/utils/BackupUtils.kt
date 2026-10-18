package com.lagradost.cloudstream3.utils

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.WorkerThread
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.plugins.PLUGINS_KEY
import com.lagradost.cloudstream3.plugins.PLUGINS_KEY_LOCAL
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.RepositoryManager
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.providers.AniListApi.Companion.ANILIST_CACHED_LIST
import com.lagradost.cloudstream3.syncproviders.providers.KitsuApi.Companion.KITSU_CACHED_LIST
import com.lagradost.cloudstream3.syncproviders.providers.MALApi.Companion.MAL_CACHED_LIST
import com.lagradost.cloudstream3.ui.settings.extensions.REPOSITORIES_KEY
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStore.getDefaultSharedPrefs
import com.lagradost.cloudstream3.utils.DataStore.getKey
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs
import com.lagradost.cloudstream3.utils.UIHelper.checkWrite
import com.lagradost.cloudstream3.utils.UIHelper.requestRW
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager.QUEUE_KEY
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_DOWNLOAD_INFO
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_RESUME_IN_QUEUE
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_RESUME_PACKAGES
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.setupStream
import com.lagradost.safefile.MediaFileContentType
import com.lagradost.safefile.SafeFile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.internal.closeQuietly
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.PrintWriter
import java.lang.System.currentTimeMillis
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupUtils {
    private const val BACKUP_FORMAT_VERSION = 3
    private const val BACKUP_PASSPHRASE_PREFS = "cloudstreamx_secure_backup"

    private val sensitiveKeys = listOf(
        AccountManager.ACCOUNT_TOKEN,
        AccountManager.ACCOUNT_IDS,
        "anilist_token",
        "anilist_user",
        "mal_user",
        "mal_token",
        "mal_refresh_token",
        "mal_unixtime",
        "open_subtitles_user",
        "subdl_user",
        "simkl_token",
        "nginx_user",
    )

    /**
     * Data which is device-bound, cached, unsafe to replay, or impossible to restore portably.
     */
    private val nonTransferableKeys = listOf(
        ANILIST_CACHED_LIST,
        MAL_CACHED_LIST,
        KITSU_CACHED_LIST,
        PLUGINS_KEY,
        PLUGINS_KEY_LOCAL,
        "biometric_key",
        "download_path_key",
        "download_path_key_visual",
        "backup_path_key",
        "backup_dir_path_key",
        DOWNLOAD_EPISODE_CACHE_BACKUP,
        DOWNLOAD_EPISODE_CACHE,
        KEY_DOWNLOAD_INFO,
        KEY_RESUME_IN_QUEUE,
        KEY_RESUME_PACKAGES,
        QUEUE_KEY,
        "auto_download_plugins_key2",
    )

    private fun String.isSensitive(): Boolean =
        sensitiveKeys.any { this.contains(it) }

    private fun String.isTransferable(includeSensitive: Boolean): Boolean {
        if (nonTransferableKeys.any { this.contains(it) }) return false
        return includeSensitive || !isSensitive()
    }

    private var restoreFileSelector: ActivityResultLauncher<Array<String>>? = null

    @Serializable
    data class BackupVars(
        @JsonProperty("_Bool") @SerialName("_Bool") val bool: Map<String, Boolean>?,
        @JsonProperty("_Int") @SerialName("_Int") val int: Map<String, Int>?,
        @JsonProperty("_String") @SerialName("_String") val string: Map<String, String>?,
        @JsonProperty("_Float") @SerialName("_Float") val float: Map<String, Float>?,
        @JsonProperty("_Long") @SerialName("_Long") val long: Map<String, Long>?,
        @JsonProperty("_StringSet") @SerialName("_StringSet") val stringSet: Map<String, Set<String>?>?,
    )

    @Serializable
    data class BackupPlugin(
        @JsonProperty("internalName") @SerialName("internalName") val internalName: String,
        @JsonProperty("pluginUrl") @SerialName("pluginUrl") val pluginUrl: String?,
        @JsonProperty("repositoryUrl") @SerialName("repositoryUrl") val repositoryUrl: String?,
        @JsonProperty("local") @SerialName("local") val local: Boolean = false,
    )

    @Serializable
    data class BackupFile(
        @JsonProperty("datastore") @SerialName("datastore") val datastore: BackupVars,
        @JsonProperty("settings") @SerialName("settings") val settings: BackupVars,
        @JsonProperty("version") @SerialName("version") val version: Int = 1,
        @JsonProperty("containsSensitiveData") @SerialName("containsSensitiveData")
        val containsSensitiveData: Boolean = false,
        @JsonProperty("plugins") @SerialName("plugins")
        val plugins: List<BackupPlugin> = emptyList(),
        @JsonProperty("namedPreferences") @SerialName("namedPreferences")
        val namedPreferences: Map<String, BackupVars> = emptyMap(),
    )

    data class RestoreResult(
        val restoredOnlinePlugins: Int,
        val failedOnlinePlugins: Int,
        val localPluginsNotRestored: Int,
        val restoredSensitiveData: Boolean,
    )

    @Suppress("UNCHECKED_CAST")
    private fun vars(data: Map<String, *>): BackupVars = BackupVars(
        data.filter { it.value is Boolean } as? Map<String, Boolean>,
        data.filter { it.value is Int } as? Map<String, Int>,
        data.filter { it.value is String } as? Map<String, String>,
        data.filter { it.value is Float } as? Map<String, Float>,
        data.filter { it.value is Long } as? Map<String, Long>,
        data.filter { it.value as? Set<String> != null } as? Map<String, Set<String>>,
    )

    /**
     * These stores are already represented by the legacy datastore/settings fields, or contain
     * a device-bound Android Keystore wrapped passphrase that must not migrate to another device.
     */
    private fun isExcludedPreferenceFile(context: Context, name: String): Boolean =
        name == PREFERENCES_NAME ||
            name == "${context.packageName}_preferences" ||
            name == BACKUP_PASSPHRASE_PREFS

    private fun captureNamedPreferences(
        context: Context,
        includeSensitive: Boolean,
    ): Map<String, BackupVars> {
        val directory = File(context.applicationInfo.dataDir, "shared_prefs")
        return directory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.name.endsWith(".xml", ignoreCase = true) }
            ?.mapNotNull { file ->
                val name = file.name.removeSuffix(".xml")
                if (isExcludedPreferenceFile(context, name)) {
                    null
                } else {
                    val values = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                        .filterKeys { it.isTransferable(includeSensitive) }
                    name to vars(values)
                }
            }
            ?.toMap()
            ?: emptyMap()
    }

    private fun isValidPreferenceFileName(name: String): Boolean =
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains('\u0000') &&
            !name.endsWith(".xml", ignoreCase = true)

    private fun SharedPreferences.Editor.putBackupVars(vars: BackupVars) {
        vars.bool?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putBoolean(key, value)
        }
        vars.int?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putInt(key, value)
        }
        vars.string?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putString(key, value)
        }
        vars.float?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putFloat(key, value)
        }
        vars.long?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putLong(key, value)
        }
        vars.stringSet?.forEach { (key, value) ->
            if (key.isTransferable(includeSensitive = true)) putStringSet(key, value?.toSet())
        }
    }

    /**
     * Restore a versioned snapshot of plugin/extension SharedPreferences. Version 3 backups are
     * always encrypted because arbitrary extension preference keys may contain credentials that
     * cannot be reliably identified by a fixed sensitive-key list.
     */
    private fun restoreNamedPreferences(context: Context, backupFile: BackupFile) {
        val invalidName = backupFile.namedPreferences.keys.firstOrNull {
            !isValidPreferenceFileName(it) || isExcludedPreferenceFile(context, it)
        }
        if (invalidName != null) {
            throw IllegalArgumentException("Invalid or protected preference file name in backup")
        }

        val directory = File(context.applicationInfo.dataDir, "shared_prefs")
        val existingNames = directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".xml", ignoreCase = true) }
            ?.map { it.name.removeSuffix(".xml") }
            .orEmpty()

        // Treat version 3 as a snapshot: remove transferable keys from current named stores before
        // applying the backup, so URLs added after the backup do not survive a restore.
        val namesToRestore = (existingNames + backupFile.namedPreferences.keys)
            .filterNot { isExcludedPreferenceFile(context, it) }
            .toSet()

        namesToRestore.forEach { name ->
            if (!isValidPreferenceFileName(name)) {
                throw IllegalArgumentException("Invalid preference file name")
            }
            val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val editor = preferences.edit()
            preferences.all.keys
                .filter { it.isTransferable(includeSensitive = true) }
                .forEach(editor::remove)
            backupFile.namedPreferences[name]?.let { editor.putBackupVars(it) }
            editor.apply()
        }
    }

    private fun getBackup(context: Context, includeSensitive: Boolean): BackupFile {
        val allData = context.getSharedPrefs().all.filter {
            it.key.isTransferable(includeSensitive)
        }
        val allSettings = context.getDefaultSharedPrefs().all.filter {
            it.key.isTransferable(includeSensitive)
        }

        val repositories = (
            context.getKey<Array<RepositoryData>>(REPOSITORIES_KEY) ?: emptyArray()
        ) + RepositoryManager.PREBUILT_REPOSITORIES

        val onlinePlugins = PluginManager.getPluginsOnline().map { plugin ->
            val repository = repositories.firstOrNull {
                PluginManager.getPluginPath(context, plugin.internalName, it.url).absolutePath ==
                    plugin.filePath
            }
            BackupPlugin(
                internalName = plugin.internalName,
                pluginUrl = plugin.url,
                repositoryUrl = repository?.url,
                local = false,
            )
        }

        val localPlugins = PluginManager.getPluginsLocal().map {
            BackupPlugin(
                internalName = it.internalName,
                pluginUrl = null,
                repositoryUrl = null,
                local = true,
            )
        }

        return BackupFile(
            datastore = vars(allData),
            settings = vars(allSettings),
            version = BACKUP_FORMAT_VERSION,
            containsSensitiveData = includeSensitive,
            plugins = onlinePlugins + localPlugins,
            namedPreferences = captureNamedPreferences(context, includeSensitive),
        )
    }

    @WorkerThread
    private fun restorePreferences(
        context: Context,
        backupFile: BackupFile,
        restoreSettings: Boolean,
        restoreDataStore: Boolean,
        secureContainer: Boolean,
    ) {
        if (backupFile.version > BACKUP_FORMAT_VERSION) {
            throw IllegalArgumentException("Backup was created by a newer unsupported version")
        }
        if (backupFile.version >= 3 && !secureContainer) {
            throw SecurityException("Version 3 backups contain named preferences and must be encrypted")
        }
        if (backupFile.containsSensitiveData && !secureContainer) {
            throw SecurityException("Sensitive backup data must be inside an encrypted container")
        }

        // Version 3 is a complete preference snapshot, not a merge. Clear transferable keys
        // first so settings/URLs added after the backup do not leak into the restored state.
        if (backupFile.version >= 3) {
            if (restoreSettings) {
                context.getDefaultSharedPrefs().edit {
                    context.getDefaultSharedPrefs().all.keys
                        .filter { it.isTransferable(includeSensitive = true) }
                        .forEach(::remove)
                }
            }
            if (restoreDataStore) {
                context.getSharedPrefs().edit {
                    context.getSharedPrefs().all.keys
                        .filter { it.isTransferable(includeSensitive = true) }
                        .forEach(::remove)
                }
            }
        }

        if (restoreSettings) {
            context.restoreMap(backupFile.settings.bool, true, secureContainer)
            context.restoreMap(backupFile.settings.int, true, secureContainer)
            context.restoreMap(backupFile.settings.string, true, secureContainer)
            context.restoreMap(backupFile.settings.float, true, secureContainer)
            context.restoreMap(backupFile.settings.long, true, secureContainer)
            context.restoreMap(backupFile.settings.stringSet, true, secureContainer)
        }

        if (restoreDataStore) {
            if (backupFile.containsSensitiveData && secureContainer) {
                context.getSharedPrefs().edit {
                    context.getSharedPrefs().all.keys
                        .filter { it.isSensitive() }
                        .forEach(::remove)
                }
            }

            context.restoreMap(backupFile.datastore.bool, includeSensitive = secureContainer)
            context.restoreMap(backupFile.datastore.int, includeSensitive = secureContainer)
            context.restoreMap(backupFile.datastore.string, includeSensitive = secureContainer)
            context.restoreMap(backupFile.datastore.float, includeSensitive = secureContainer)
            context.restoreMap(backupFile.datastore.long, includeSensitive = secureContainer)
            context.restoreMap(backupFile.datastore.stringSet, includeSensitive = secureContainer)
        }

        if (backupFile.version >= 3) {
            restoreNamedPreferences(context, backupFile)
        }

        AccountManager.refreshCachedAccounts()
        AccountManager.syncApis.forEach { it.requireLibraryRefresh = true }
    }

    private suspend fun restorePlugins(
        activity: FragmentActivity,
        backupFile: BackupFile,
    ): Triple<Int, Int, Int> {
        val localCount = backupFile.plugins.count { it.local }
        val online = backupFile.plugins.filterNot { it.local }

        // Version 2+ contains an authoritative online-plugin manifest. Remove online
        // plugins that are not part of the snapshot so restore does not silently
        // merge stale plugins from the current installation.
        if (backupFile.version >= 2) {
            val expected = online.map { it.internalName to it.pluginUrl }.toSet()
            PluginManager.getPluginsOnline()
                .filter { (it.internalName to it.url) !in expected }
                .forEach { PluginManager.deletePlugin(java.io.File(it.filePath)) }
        }

        if (online.isEmpty()) return Triple(0, 0, localCount)

        val repositories = (
            activity.getKey<Array<RepositoryData>>(REPOSITORIES_KEY) ?: emptyArray()
        ) + RepositoryManager.PREBUILT_REPOSITORIES

        var restored = 0
        var failed = 0

        for (descriptor in online) {
            val repository = repositories.firstOrNull { it.url == descriptor.repositoryUrl }
            if (repository == null) {
                failed++
                continue
            }

            val available = runCatching {
                RepositoryManager.getRepoPlugins(repository)?.firstOrNull {
                    it.plugin.internalName == descriptor.internalName &&
                        (descriptor.pluginUrl == null || it.plugin.url == descriptor.pluginUrl)
                }
            }.getOrNull()

            if (available == null || available.plugin.status == com.lagradost.cloudstream3.PROVIDER_STATUS_DOWN) {
                failed++
                continue
            }

            val success = PluginManager.downloadPlugin(
                activity = activity,
                pluginUrl = available.plugin.url,
                pluginHash = available.plugin.fileHash,
                internalName = available.plugin.internalName,
                repositoryUrl = repository.url,
                loadPlugin = true,
            )
            if (success) restored++ else failed++
        }

        return Triple(restored, failed, localCount)
    }

    private suspend fun restoreBackup(
        activity: FragmentActivity,
        backupFile: BackupFile,
        secureContainer: Boolean,
    ): RestoreResult {
        restorePreferences(
            context = activity,
            backupFile = backupFile,
            restoreSettings = true,
            restoreDataStore = true,
            secureContainer = secureContainer,
        )

        val (restored, failed, local) = restorePlugins(activity, backupFile)
        return RestoreResult(
            restoredOnlinePlugins = restored,
            failedOnlinePlugins = failed,
            localPluginsNotRestored = local,
            restoredSensitiveData = backupFile.containsSensitiveData && secureContainer,
        )
    }

    /**
     * All new backups are encrypted. Automatic callers reuse a passphrase protected by
     * Android Keystore; users must create or restore one encrypted backup first.
     */
    fun backup(context: Context?, passphrase: CharArray? = null) = ioSafe {
        if (context == null) return@ioSafe
        var fileStream: OutputStream? = null
        var printStream: PrintWriter? = null
        var effectivePassphrase: CharArray? = null

        try {
            if (!context.checkWrite()) {
                showToast(R.string.backup_failed, Toast.LENGTH_LONG)
                context.getActivity()?.requestRW()
                return@ioSafe
            }

            effectivePassphrase = passphrase ?: BackupPassphraseStore.load(context)
            if (effectivePassphrase == null) {
                showToast(R.string.backup_passphrase_required, Toast.LENGTH_LONG)
                return@ioSafe
            }
            val date = SimpleDateFormat("yyyy_MM_dd_HH_mm", Locale.getDefault())
                .format(Date(currentTimeMillis()))
            val displayName = "CS3_Backup_${date}"
            val backupFile = getBackup(context, includeSensitive = true)
            val text = BackupCrypto.encrypt(
                backupFile.toJson(),
                effectivePassphrase,
            ).toJson()
            val stream = setupBackupStream(context, displayName)

            fileStream = stream.openNew()
            printStream = PrintWriter(fileStream)
            printStream.print(text)
            showToast(R.string.backup_success, Toast.LENGTH_LONG)
        } catch (e: Exception) {
            logError(e)
            try {
                showToast(
                    txt(R.string.backup_failed_error_format, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG,
                )
            } catch (nested: Exception) {
                logError(nested)
            }
        } finally {
            effectivePassphrase?.fill('\u0000')
            printStream?.closeQuietly()
            fileStream?.closeQuietly()
        }
    }

    fun FragmentActivity.backupPrompt() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.backup_passphrase_hint)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.backup_passphrase_title)
            .setMessage(R.string.backup_passphrase_message)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val passphrase = input.text?.toString()?.toCharArray() ?: charArrayOf()
                if (passphrase.size < 8) {
                    showToast(R.string.backup_passphrase_too_short, Toast.LENGTH_LONG)
                    passphrase.fill('\u0000')
                } else {
                    BackupPassphraseStore.save(this, passphrase)
                    backup(this, passphrase)
                }
            }
            .show()
    }

    @Throws(IOException::class)
    private fun setupBackupStream(
        context: Context,
        name: String,
        ext: String = "txt",
    ): DownloadObjects.StreamData {
        return setupStream(
            baseFile = getCurrentBackupDir(context).first ?: getDefaultBackupDir(context)
            ?: throw IOException("Bad config"),
            name,
            folder = null,
            extension = ext,
            tryResume = false,
        )
    }

    fun FragmentActivity.setUpBackup() {
        try {
            restoreFileSelector =
                registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                    if (uri == null) return@registerForActivityResult
                    val activity = this
                    ioSafe {
                        try {
                            val text = activity.contentResolver.openInputStream(uri)
                                ?.bufferedReader()
                                ?.use { it.readText() }
                                ?: return@ioSafe

                            val encrypted = runCatching {
                                parseJson<EncryptedBackupEnvelope>(text)
                            }.getOrNull()?.takeIf {
                                it.format == BackupCrypto.FORMAT
                            }

                            if (encrypted != null) {
                                main {
                                    activity.restoreEncryptedPrompt(encrypted)
                                }
                            } else {
                                val restoredValue = parseJson<BackupFile>(text)
                                val result = restoreBackup(
                                    activity = activity,
                                    backupFile = restoredValue,
                                    secureContainer = false,
                                )
                                activity.showRestoreResult(result)
                            }
                        } catch (e: Exception) {
                            logError(e)
                            main {
                                showToast(
                                    getString(R.string.restore_failed_format)
                                        .format(e.message ?: e.javaClass.simpleName)
                                )
                            }
                        }
                    }
                }
        } catch (e: Exception) {
            logError(e)
        }
    }

    private fun FragmentActivity.restoreEncryptedPrompt(envelope: EncryptedBackupEnvelope) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.backup_passphrase_hint)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.restore_passphrase_title)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val passphrase = input.text?.toString()?.toCharArray() ?: charArrayOf()
                ioSafe {
                    try {
                        val plainText = BackupCrypto.decrypt(envelope, passphrase)
                        val restoredValue = parseJson<BackupFile>(plainText)
                        val result = restoreBackup(
                            activity = this@restoreEncryptedPrompt,
                            backupFile = restoredValue,
                            secureContainer = true,
                        )
                        BackupPassphraseStore.save(this@restoreEncryptedPrompt, passphrase)
                        showRestoreResult(result)
                    } catch (e: Exception) {
                        logError(e)
                        main {
                            showToast(R.string.restore_passphrase_failed, Toast.LENGTH_LONG)
                        }
                    } finally {
                        passphrase.fill('\u0000')
                    }
                }
            }
            .show()
    }

    private fun FragmentActivity.showRestoreResult(result: RestoreResult) {
        main {
            showToast(
                txt(
                    R.string.restore_success_details,
                    result.restoredOnlinePlugins,
                    result.failedOnlinePlugins,
                    result.localPluginsNotRestored,
                ),
                Toast.LENGTH_LONG,
            )
            runOnUiThread { recreate() }
        }
    }

    fun FragmentActivity.restorePrompt() {
        runOnUiThread {
            try {
                restoreFileSelector?.launch(
                    arrayOf(
                        "text/plain",
                        "text/str",
                        "text/x-unknown",
                        "application/json",
                        "unknown/unknown",
                        "content/unknown",
                        "application/octet-stream",
                    )
                )
            } catch (e: Exception) {
                showToast(e.message)
                logError(e)
            }
        }
    }

    private fun <T> Context.restoreMap(
        map: Map<String, T>?,
        isEditingAppSettings: Boolean = false,
        includeSensitive: Boolean = false,
    ) {
        val editor = DataStore.editor(this, isEditingAppSettings)
        map?.forEach {
            if (it.key.isTransferable(includeSensitive)) {
                editor.setKeyRaw(it.key, it.value)
            }
        }
        editor.apply()
    }

    fun getDefaultBackupDir(context: Context): SafeFile? {
        return SafeFile.fromMedia(context, MediaFileContentType.Downloads)
    }

    fun getCurrentBackupDir(context: Context): Pair<SafeFile?, String?> {
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
        val basePathSetting =
            settingsManager.getString(context.getString(R.string.backup_path_key), null)
        return baseBackupPathToFile(context, basePathSetting) to basePathSetting
    }

    private fun baseBackupPathToFile(context: Context, path: String?): SafeFile? {
        return when {
            path.isNullOrBlank() -> getDefaultBackupDir(context)
            path.startsWith("content://") -> SafeFile.fromUri(context, path.toUri())
            else -> SafeFile.fromFilePath(context, path)
        }
    }
}
