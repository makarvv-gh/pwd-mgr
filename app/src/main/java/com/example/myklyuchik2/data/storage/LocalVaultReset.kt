package com.example.myklyuchik2.data.storage

import android.content.Context
import android.util.Log
import com.example.myklyuchik2.utils.AppInitializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The ONLY place in the app allowed to delete local vault data.
 *
 * It is invoked exclusively from the user-confirmed destructive branch of the
 * vault-recovery screen (see `MainViewModel.confirmVaultReset`) — never as an
 * implicit "repair" of a vault that merely failed to open.
 *
 * Nothing here regenerates keys: after the vault, the install marker, the stored
 * password and the one-way master-password verifier record are gone, the existing
 * first-time-setup path lazily creates a fresh non-auth-bound key under the same
 * alias and a fresh verifier salt.
 */
object LocalVaultReset {

	private const val TAG = "LocalVaultReset"
	private const val DATA_FILE_NAME = "passwords.enc"

	/** Which step failed. Used for a safe, secret-free error message only. */
	enum class Step { VAULT_FILE, INSTALL_MARKER, STORED_PASSWORD, VERIFIER }

	data class Result(val success: Boolean, val failedStep: Step? = null)

	/**
	 * Deletes, in this order: `filesDir/passwords.enc`, the install marker, the stored
	 * master password (prefs + AndroidKeyStore alias) and the one-way master-password
	 * verifier record (its own prefs file).
	 *
	 * The caller is responsible for clearing the in-memory state afterwards
	 * (`MainViewModel` resets its `UiState`, including the entry lists and the
	 * vault-open state) and for leaving the app so the next launch starts clean.
	 */
	suspend fun resetAll(context: Context): Result = withContext(Dispatchers.IO) {
		val appContext = context.applicationContext

		// 1. The encrypted vault and its ciphertext.
		val vaultFile = File(appContext.filesDir, DATA_FILE_NAME)
		try {
			SecureStorage.deleteDataFile(vaultFile.absolutePath)
		} catch (e: Exception) {
			Log.e(TAG, "Failed to delete the vault file", e)
			return@withContext Result(false, Step.VAULT_FILE)
		}
		if (vaultFile.exists()) {
			return@withContext Result(false, Step.VAULT_FILE)
		}

		// 2. The install marker, so the next launch resolves to FirstTimeUse.
		try {
			AppInitializer.clearInstallMarker(appContext)
		} catch (e: Exception) {
			Log.e(TAG, "Failed to clear the install marker", e)
			return@withContext Result(false, Step.INSTALL_MARKER)
		}
		if (!AppInitializer.isFirstUse(appContext)) {
			return@withContext Result(false, Step.INSTALL_MARKER)
		}

		// 3. The stored master password: prefs are cleared before the key alias is
		// deleted, so no ciphertext is left behind pointing at the removed key.
		val storedPasswordCleared =
			SecurePasswordStorage.getInstance(appContext).resetStoredPassword()
		if (!storedPasswordCleared) {
			return@withContext Result(false, Step.STORED_PASSWORD)
		}

		// 4. The one-way master-password verifier record. Cleared last so a partial failure still
		// leaves the app in a first-use state: the vault and marker are already gone.
		val verifierCleared = MasterPasswordVerifier.getInstance(appContext).clear()
		if (!verifierCleared) {
			return@withContext Result(false, Step.VERIFIER)
		}

		Log.d(TAG, "Local vault reset completed")
		Result(true)
	}
}
