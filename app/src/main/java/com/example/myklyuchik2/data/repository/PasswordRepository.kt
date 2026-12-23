package com.example.myklyuchik2.data.repository

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.lifecycle.ViewModel
import com.example.myklyuchik2.data.storage.MasterPasswordVerifier
import com.example.myklyuchik2.data.storage.SecurePasswordStorage
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.model.PasswordEntry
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

	suspend fun getCurrentPassword(): String? = withContext(Dispatchers.IO) {
		securePasswordStorage.decryptPassword()
	}

	suspend fun isPasswordSet(): Boolean = securePasswordStorage.isPasswordSet()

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

		return try {
			val currentPassword = getCurrentPassword() ?: return false
			if (!constantTimeCompare(oldPassword, currentPassword)) {
				return false
			}

			val dataPath = File(appContext.filesDir, "passwords.enc").absolutePath
			val vaultExists = File(dataPath).exists()

			// Read entries from DISK, never from UI state, and do it BEFORE storing the new
			// password: a failed read must abort without having mutated anything.
			val currentEntries = if (vaultExists) {
				SecureStorage.loadEncrypted(dataPath, currentPassword)
			} else {
				emptyList()
			}

			if (!securePasswordStorage.encryptAndStorePassword(newPassword)) {
				return false
			}

			// No vault file yet: the stored password is changed and there is nothing to rekey.
			if (vaultExists) {
				val container = SecureStorage.readContainer(dataPath)
				if (container.salt.isNullOrEmpty()) {
					Log.e("PasswordRepository", "Error re-encrypting entries: missing salt")
					return false
				}
				val salt = Base64.decode(container.salt, Base64.URL_SAFE or Base64.NO_WRAP)
				SecureStorage.saveEncryptedWithSalt(currentEntries, newPassword, dataPath, salt)
				// Keep the one-way verifier in step with the new password. Its salt is unchanged and
				// equals the container salt, so the record's key stays the vault's key. Only when a
				// record already exists: a legacy install with no verifier still authenticates through
				// the stored-password path.
				val verifier = MasterPasswordVerifier.getInstance(mainViewModel.getContext())
				val existing = verifier.load()
				if (existing != null && !verifier.replaceForPassword(newPassword, existing.salt)) {
					return false
				}
			}

			val verifyPassword = getCurrentPassword()
			verifyPassword != null && constantTimeCompare(verifyPassword, newPassword)
		} catch (e: Exception) {
			Log.w("PasswordRepository", "Password change failed")
			false
		}
	}

	private fun constantTimeCompare(a: String, b: String): Boolean {
		var result = 0
		for (i in 0 until a.length.coerceAtMost(b.length)) {
			result = result or (a[i].code xor b[i].code)
		}
		return result == 0 && a.length == b.length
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
