package com.example.myklyuchik2.ui.csvimport

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.DataState
import com.example.myklyuchik2.data.storage.MasterPasswordVerifier
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultBlockReason
import com.example.myklyuchik2.R
import com.example.myklyuchik2.ui.main.MainViewModel
import com.example.myklyuchik2.utils.AppInitializer
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Headless CSV import host.
 *
 * It replaces the old `CsvImportActivity`, which was a leftover from the times when the
 * app showed its own "Select a CSV file" screen instead of the system document picker.
 * The button on that screen is long gone, but the Activity kept drawing an empty themed
 * window for a moment before the user was returned to Settings — it did not follow the
 * day/night color scheme and simply slowed the app down.
 *
 * Now nothing is drawn at all: [SettingsScreen] registers an [ActivityResultLauncher] with
 * [androidx.activity.compose.rememberLauncherForActivityResult] and launches the system
 * picker directly. When a file comes back, this ViewModel parses it, persists the entries
 * into the encrypted store, updates the shared [MainViewModel] state and finishes the
 * request itself — so the user never leaves the Settings screen.
 */
class CsvImportHost(private val mainViewModel: MainViewModel) : ViewModel() {

        companion object {
                private const val TAG = "CsvImportHost"

                /**
                 * Factory that hands out a ViewModel bound to the process-wide
                 * [MainViewModel] singleton, so the import always refreshes the state
                 * the visible screens observe.
                 */
                fun factory(mainViewModel: MainViewModel): ViewModelProvider.Factory =
                        object : ViewModelProvider.Factory {
                                @Suppress("UNCHECKED_CAST")
                                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                                        return CsvImportHost(mainViewModel) as T
                                }
                        }

                /**
                 * Keeps read access to [uri] after the result callback returns, so the
                 * (potentially suspending) parsing can't be interrupted by a revoked grant.
                 */
                fun persistReadPermission(context: Context, uri: Uri) {
                        try {
                                context.contentResolver.takePersistableUriPermission(
                                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (e: SecurityException) {
                                // Some providers don't grant persistable permissions; the one-time
                                // grant is still enough to read the file while the app is alive.
                                Log.w(TAG, "Persistable permission not available", e)
                        }
                }
        }

        /**
         * Reads and imports the CSV file at [uri]. All failures are reported through the
         * [MainViewModel] event channel (a snackbar on the main screen) instead of a UI of
         * their own — again, so that no extra screen ever has to be drawn.
         */
        fun importCsv(uri: Uri, context: Context) {
                viewModelScope.launch {
                        // Central write gate: an unopened or blocked vault must never be
                        // overwritten by an import, not even before the file is parsed.
                        if (!mainViewModel.mayWriteVault()) {
                                notifyError(context.getString(R.string.vault_write_refused_import))
                                return@launch
                        }
                        try {
                                val entries = parseCsv(uri, context)

                                if (entries == null) {
                                        // The error was already reported by parseCsv() through
                                        // the MainViewModel event channel.
                                        return@launch
                                }

                                if (!persistEntries(entries)) return@launch
                                Log.d(TAG, "Imported ${entries.size} entries from $uri")
                                notifySuccess("Импортировано записей: ${entries.size}")
                        } catch (e: Exception) {
                                Log.e(TAG, "ERROR processing file: $uri", e)
                                notifyError("Ошибка импорта: ${e.message}")
                        }
                }
        }

        // ==================== Internals ====================

        /** Returns the parsed entries, or null when the file could not be imported. */
        private suspend fun parseCsv(uri: Uri, context: Context): List<PasswordEntry>? {
                val inputStream = withContext(Dispatchers.IO) {
                        try {
                                context.contentResolver.openInputStream(uri)
                        } catch (e: Exception) {
                                Log.e(TAG, "Cannot open $uri", e)
                                null
                        }
                } ?: run {
                        notifyError("Не удалось открыть файл")
                        return null
                }

                val rawBytes = withContext(Dispatchers.IO) { inputStream.use { it.readBytes() } }
                if (rawBytes.isEmpty()) {
                        notifyError("Файл пуст")
                        return null
                }

                val decodedText = String(rawBytes, charset("windows-1251"))
                val lines = decodedText.split("\r\n", "\n", "\r").map { it.trim() }

                if (lines.size <= 1) {
                        notifyError("Файл содержит только заголовок или отсутствуют данные")
                        return null
                }

                Log.d(TAG, "First line: ${lines.first()}")

                val header = lines.first().split(",").map { it.trim().lowercase() }
                val indexOfResource = header.indexOf("resource_name")
                val indexOfLogin = header.indexOf("login")
                val indexOfPassword = header.indexOf("password")

                if (indexOfResource == -1 || indexOfLogin == -1 || indexOfPassword == -1) {
                        notifyError("Неверный формат CSV файла")
                        return null
                }

                val entries = mutableListOf<PasswordEntry>()
                for (i in 1 until lines.size) {
                        val line = lines[i]
                        val columns = line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)".toRegex())
                                .map { it.trim().removeSurrounding("\"") }

                        fun get(idx: Int) = if (idx in columns.indices) columns[idx] else ""

                        val resourceName = get(indexOfResource)
                        if (resourceName.isBlank()) continue

                        val tagsStr = get(header.indexOf("tags"))
                        val tags = if (tagsStr.isNotBlank()) tagsStr.split(",")
                                .map { it.trim() } else emptyList()

                        entries.add(
                                PasswordEntry(
                                        resourceName = resourceName,
                                        login = get(indexOfLogin),
                                        password = get(indexOfPassword),
                                        changeDate = get(header.indexOf("change_date")),
                                        url = get(header.indexOf("url")),
                                        email = get(header.indexOf("email")),
                                        authCode = get(header.indexOf("auth_code")),
                                        notes = get(header.indexOf("notes")),
                                        tags = tags
                                )
                        )
                }
                if (entries.isEmpty()) {
                        notifyError("Файл не содержит данных")
                        return null
                }
                return entries
        }

        /**
         * State-aware persistence, mirroring what happens when a single entry is saved.
         *
         * Fail-closed rules:
         * - the central [MainViewModel.mayWriteVault] gate refuses every write while the vault
         *   is blocked or while an existing vault file has not been opened;
         * - an existing but unreadable data file is never deleted or "repaired" here: the vault
         *   is marked blocked and the user has to recover it explicitly;
         * - a blank salt is never replaced by a freshly generated one, because that would make
         *   the existing ciphertext undecryptable;
         * - a spurious vault (data file without the install marker) is never overwritten.
         */
        private suspend fun persistEntries(entries: List<PasswordEntry>): Boolean {
                val appContext = mainViewModel.getContext()
                val dataPath = File(appContext.filesDir, "passwords.enc").absolutePath

                if (!mainViewModel.mayWriteVault()) {
                        notifyError(appContext.getString(R.string.vault_write_refused_import))
                        return false
                }

                return when (AppInitializer.determineDataState(appContext)) {
                        DataState.FirstTimeUse, DataState.NoDataYet -> {
                                // Legitimate first-time creation: no vault file exists yet. Reuse the
                                // verifier's salt when a record exists; generateSalt() is the legacy fallback.
                                val salt = MasterPasswordVerifier.getInstance(appContext).load()?.salt
                                        ?: CryptoService.generateSalt()
                                // A null result is a REFUSAL (no key / locked): nothing was written or blocked.
                                val ok = withContext(Dispatchers.IO) {
                                        mainViewModel.withSessionKey { k ->
                                                SecureStorage.createEncryptedWithKey(entries, k, dataPath, salt)
                                                true
                                        }
                                }
                                if (ok == null) {
                                        notifyError(appContext.getString(R.string.vault_write_refused_import))
                                        return false
                                }
                                AppInitializer.markAppInitialized(appContext)
                                mainViewModel.saveAndReload(entries)
                                true
                        }

                        DataState.NormalUse -> {
                                if (!SecureStorage.hasValidData(dataPath)) {
                                        // Never delete the file here: block the vault and let the
                                        // user decide through the recovery screen.
                                        mainViewModel.markVaultBlocked(VaultBlockReason.OPEN_FAILED)
                                        notifyError("Файл данных повреждён: требуется восстановление хранилища")
                                        return false
                                }
                                // App initialized, data file exists - append imported entries and re-encrypt,
                                // preserving the existing salt.
                                val currentEntries = mainViewModel.uiState.value.allEntries
                                val newEntries = currentEntries + entries
                                val container = withContext(Dispatchers.IO) { SecureStorage.readContainer(dataPath) }
                                if (container.salt.isNullOrEmpty()) {
                                        // Missing salt means the container cannot be read correctly;
                                        // writing with a new salt would silently destroy the vault.
                                        mainViewModel.markVaultBlocked(VaultBlockReason.OPEN_FAILED)
                                        notifyError("Файл данных повреждён: требуется восстановление хранилища")
                                        return false
                                }
                                // saveEncryptedWithKey preserves the stored salt itself: no manual decode.
                                // A null result is a REFUSAL (no key / locked): nothing was written or blocked.
                                val ok = withContext(Dispatchers.IO) {
                                        mainViewModel.withSessionKey { k ->
                                                SecureStorage.saveEncryptedWithKey(newEntries, k, dataPath)
                                                true
                                        }
                                }
                                if (ok == null) {
                                        notifyError(appContext.getString(R.string.vault_write_refused_import))
                                        return false
                                }
                                // Update the SHARED MainViewModel so the visible UI refreshes immediately.
                                mainViewModel.saveAndReload(newEntries)
                                true
                        }

                        DataState.SpuriousData -> {
                                // Existing vault without an install marker: nothing may be written
                                // over it and it must not be adopted. Only the explicit reset can
                                // clear it.
                                mainViewModel.markVaultBlocked(VaultBlockReason.ORPHANED_VAULT)
                                notifyError("Найдено существующее хранилище: требуется восстановление")
                                false
                        }
                }
        }

        private suspend fun notifyError(message: String) {
                mainViewModel.notifyCsvImportError(message)
        }

        private suspend fun notifySuccess(message: String) {
                mainViewModel.notifyCsvImportSuccess(message)
        }
}
