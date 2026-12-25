package com.example.myklyuchik2.data.repository

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.storage.MasterPasswordVerifier
import com.example.myklyuchik2.data.storage.SecurePasswordStorage
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultOpenException
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.VaultBlockReason
import com.example.myklyuchik2.ui.main.MainViewModel
import java.io.File
import kotlin.io.path.Path
import kotlin.io.path.exists
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PasswordRepository private constructor(
	context: Context, // Rename to appContext to be explicit
	private val mainViewModel: MainViewModel
) : ViewModel() {
	private val appContext = context.applicationContext
	companion object {
		@Volatile
		private var instance: PasswordRepository? = null

		fun getInstance(context: Context, mainViewModel: MainViewModel): PasswordRepository {
			return instance ?: synchronized(this) {
				PasswordRepository(context.applicationContext, mainViewModel).also {
					instance = it
				}
			}
		}
	}

	private val securePasswordStorage = SecurePasswordStorage.getInstance(context)

	suspend fun isPasswordSet(): Boolean = securePasswordStorage.isPasswordSet()

	/**
	 * Changes the master password by rekeying the vault under the SAME salt, then updating the
	 * one-way verifier LAST.
	 *
	 * Guarantees and ordering:
	 * - The salt never changes across a password change: the new key is derived from
	 *   [newPassword] and the existing record's salt (record.salt), so the container salt and the
	 *   verifier salt stay unified for the install's lifetime.
	 * - The old password is checked with a single derivation via
	 *   [MasterPasswordVerifier.deriveAndCheck]; on a mismatch nothing is touched.
	 * - The vault file is re-encrypted with the new key and immediately read back under it to
	 *   verify the write BEFORE the verifier is touched — this is what makes adopting the new key
	 *   sound.
	 * - The verifier is written LAST ([MasterPasswordVerifier.replaceForPassword]). If that write
	 *   fails, the vault is rolled back with the still-live old key so the pair stays consistent;
	 *   if even the rollback fails, the session is blocked (OPEN_FAILED) rather than leaving a
	 *   mismatched vault/verifier pair writable.
	 * - Residual window: process death between the vault rekey and the verifier write leaves
	 *   vault=new / record=old, which lands the user on the recovery screen. Accepted; a
	 *   two-phase commit scheme is out of scope.
	 * - Both derived keys are zeroized before returning; neither escapes this function.
	 *   ChangePasswordScreen's rekeyAfterPasswordChange derives and adopts its own key.
	 *
	 * Note: the legacy stored-password copy is intentionally NOT updated here anymore; for an
	 * install with a verifier it is inert and it is deleted wholesale in a later commit.
	 *
	 * @return true when both artifacts now check out under [newPassword]; false on any refusal or
	 *         failure (empty inputs, vault not open, no verifier record, wrong old password,
	 *         genuine vault-open failure).
	 */
	suspend fun changePassword(oldPassword: String, newPassword: String): Boolean {
		if (oldPassword.isEmpty() || newPassword.isEmpty()) {
			return false
		}

		// Fail closed: a password change rewrites the whole vault, so it is only allowed
		// while the existing vault is open (never while it is blocked or unopened).
		if (!mainViewModel.mayWriteVault()) {
			Log.w("PasswordRepository", "Password change refused: the vault is not open")
			return false
		}

		val verifier = MasterPasswordVerifier.getInstance(mainViewModel.getContext())
		val record = verifier.load() ?: return false // No verifier record -> refuse.

		val dataPath = File(appContext.filesDir, "passwords.enc").absolutePath

		// All storage work runs on Dispatchers.IO and OUTSIDE any key-holder block; nothing here
		// suspends while a key is adopted. Keys live only in this scope and are zeroized at the end.
		var oldKey: ByteArray? = null
		var newKey: ByteArray? = null
		try {
			val (oldOk, derivedOldKey) = verifier.deriveAndCheck(oldPassword, record)
			oldKey = derivedOldKey
			if (!oldOk || derivedOldKey == null) {
				// Wrong old password: nothing touched.
				return false
			}

			val rekeyed = withContext(Dispatchers.IO) {
				val vaultExists = File(dataPath).exists()
				val entries = if (vaultExists) {
					SecureStorage.loadEncryptedWithKey(dataPath, derivedOldKey)
				} else {
					emptyList()
				}

				val derivedNewKey = CryptoService.deriveKeyForSalt(newPassword, record.salt) // SAME salt
				newKey = derivedNewKey

				if (vaultExists) {
					SecureStorage.saveEncryptedWithKey(entries, derivedNewKey, dataPath)
					// VERIFY the write before touching the verifier: this is what makes
					// adopting a key sound.
					SecureStorage.loadEncryptedWithKey(dataPath, derivedNewKey)
				}

				if (!verifier.replaceForPassword(newPassword, record.salt)) {
					// RESTORE-ON-FAILURE: the vault is already under the new key while the record
					// still checks the old one. Roll the vault back with the old key, which is
					// still live in scope.
					if (vaultExists) {
						try {
							SecureStorage.saveEncryptedWithKey(entries, derivedOldKey, dataPath)
						} catch (e: Exception) {
							// Both artifacts now disagree and cannot be reconciled: hand the
							// situation to the recovery screen rather than leaving a mismatched
							// pair writable.
							mainViewModel.markVaultBlocked(VaultBlockReason.OPEN_FAILED)
						}
					}
					false
				} else {
					true
				}
			}
			return rekeyed
		} catch (e: VaultOpenException) {
			// Genuine open failure: refuse without blocking — the load path elsewhere owns
			// corruption handling.
			Log.w("PasswordRepository", "Password change failed: vault could not be opened")
			return false
		} catch (e: Exception) {
			Log.w("PasswordRepository", "Password change failed")
			return false
		} finally {
			oldKey?.fill(0)
			newKey?.fill(0)
		}
	}

	/*suspend fun initializeEmptyFile(masterPassword: String): Boolean = withContext(Dispatchers.IO) {
		try {
			val dataPath = File(appContext.filesDir, "passwords.enc")
			if (!dataPath.exists()) {
				val emptyEntries = emptyList<PasswordEntry>()
				val salt = generateSalt()
				val container = StorageContainer(
					salt = Base64.encodeToString(salt, Base64.URL_SAFE or Base64.NO_WRAP),
					encrypted_data = ""
				)
				File(dataPath).writeText(gson.toJson(container))
			}
			true
		} catch (e: Exception) {
			Log.e("PasswordRepository", "Error initializing empty file", e)
			false
		}
	}*/

}
