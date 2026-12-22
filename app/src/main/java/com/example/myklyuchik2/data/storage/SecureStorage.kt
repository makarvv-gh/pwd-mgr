package com.example.myklyuchik2.data.storage


import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.model.PasswordEntry
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import android.util.Log

/**
 * Represents the possible states of the data file and marker file combination
 */
sealed class DataState {
	/**
	 * Indicates that a data file exists but no marker file is present, i.e. a vault was
	 * found after a reinstall or a restore. Nothing is deleted: the app shows the
	 * blocking vault-recovery screen and only an explicit, confirmed user action may
	 * remove the file.
	 */
	object SpuriousData : DataState()

	/**
	 * Indicates that neither data file nor marker file exists
	 * This is the first-time use state
	 */
	object FirstTimeUse : DataState()

	/**
	 * Indicates that both data file and marker file exist
	 * This is the normal use state
	 */
	object NormalUse : DataState()

	/**
	 * Indicates that the marker file exists but no data file is present yet.
	 * The app has been initialized (master password set) but the user has not
	 * entered or imported any entries so far. Treated as a normal launch:
	 * show the regular splash screen and an empty list on the Main screen.
	 */
	object NoDataYet : DataState()
}

/**
 * SecureStorage object handles encrypted data persistence
 */
object SecureStorage {

	data class StorageContainer(
		val salt: String,
		val encrypted_data: String
	)

	private val gson = Gson()

	fun saveEncryptedWithSalt(
		entries: List<PasswordEntry>,
		masterPassword: String,
		outputFile: String,
		salt: ByteArray
	) {
		VaultOpenTracker.requireOpenForWrite(outputFile)
		val plainJson = gson.toJson(entries.map { it.toDict() })
		val encrypted = CryptoService.encryptWithSalt(plainJson, masterPassword, salt)
		val container = StorageContainer(encrypted.salt, encrypted.encryptedData)
		File(outputFile).writeText(gson.toJson(container))
	}

	// Existing saveEncrypted method modified to use the new method
	fun saveEncrypted(
		entries: List<PasswordEntry>,
		masterPassword: String,
		outputFile: String
	) {
		val stored = readContainer(outputFile)
		val salt = CryptoService.saltOf(
			CryptoService.EncryptedContainer(stored.salt, stored.encrypted_data)
		)
		saveEncryptedWithSalt(entries, masterPassword, outputFile, salt)
	}

	/**
	 * Loads the entries of the vault at [inputFile] using [masterPassword].
	 *
	 * Step 3b-1: this is now a thin wrapper over the shared fail-closed parse — it derives
	 * the combined key from the container salt via [CryptoService.deriveKeyForContainer] and
	 * decrypts through the same key-based path as [loadEncryptedWithKey], so there is exactly
	 * ONE parse implementation and the password/key entry points cannot drift. Behaviour is
	 * unchanged: same exceptions, same order of checks (the derivation runs inside the
	 * fail-closed reader, so a malformed container still fails before any PBKDF2 work).
	 */
	fun loadEncrypted(inputFile: String, masterPassword: String): List<PasswordEntry> {
		return openVault(inputFile) { container ->
			CryptoService.decryptFromContainer(
					container,
					CryptoService.deriveKeyForContainer(container, masterPassword)
			)
		}
	}

	/**
	 * Loads the entries of the vault at [inputFile] with an already derived [combinedKey]
	 * (the 32-byte key produced by [CryptoService.deriveKeyForContainer]). This is the path a
	 * session-key caller uses; it reuses the IDENTICAL fail-closed parse as [loadEncrypted]:
	 * missing file → empty list, existing file → every failure becomes [VaultOpenException].
	 *
	 * A wrong key fails the token HMAC, which [VaultOpenReader] converts to
	 * [VaultOpenException] — callers must treat that as an open failure and must not write.
	 */
	fun loadEncryptedWithKey(inputFile: String, combinedKey: ByteArray): List<PasswordEntry> {
		return openVault(inputFile) { container ->
			CryptoService.decryptFromContainer(container, combinedKey)
		}
	}

	/**
	 * The single fail-closed vault-open parse shared by both entry points above.
	 *
	 * Fails closed: a missing file is the legitimate "no data yet" case and yields an
	 * empty list, but an EXISTING file that cannot be read, parsed or decrypted throws
	 * [VaultOpenException] instead of pretending the vault is empty. Callers must not
	 * write anything after such a failure — see [VaultWriteGuard]. [decrypt] receives the
	 * validated container fields and returns the plaintext JSON.
	 */
	private fun openVault(
		inputFile: String,
		decrypt: (CryptoService.EncryptedContainer) -> String
	): List<PasswordEntry> {
		val file = File(inputFile)
		// Case A: no vault file yet — legitimate "no data" behaviour, not an error.
		if (!file.exists()) return emptyList()

		// Cases B/C: the file exists, so every failure is a vault-open failure.
		return VaultOpenReader.openExisting {
			val jsonContent = file.readText()
			// A blank file that exists is a malformed container, not an empty vault.
			if (jsonContent.trim().isEmpty()) throw VaultOpenException()

			val container: StorageContainer? =
					gson.fromJson(jsonContent, StorageContainer::class.java)
			if (container == null ||
					container.salt.isBlank() ||
					container.encrypted_data.isBlank()
			) {
				throw VaultOpenException()
			}

			val decryptedJson = decrypt(
					CryptoService.EncryptedContainer(container.salt, container.encrypted_data)
			)

			val type = object : TypeToken<List<Map<String, Any>>>() {}.type
			val listOfMaps: List<Map<String, Any>> =
					gson.fromJson(decryptedJson, type) ?: throw VaultOpenException()
			listOfMaps.map { PasswordEntry.fromDict(it) }
		}
	}

	fun readContainer(filePath: String): StorageContainer {
		val file = File(filePath)
		if (!file.exists()) return StorageContainer("", "")

		val jsonContent = file.readText()
		return try {
			gson.fromJson(jsonContent, StorageContainer::class.java) ?: StorageContainer("", "")
		} catch (e: Exception) {
			StorageContainer("", "")
		}
	}
	/**
	 * Checks if the data file exists and contains valid encrypted data.
	 * @param inputFile Path to the encrypted data file
	 * @return true if the file exists and contains both salt and encrypted data
	 */
	fun hasValidData(inputFile: String): Boolean {
		val file = File(inputFile)
		if (!file.exists()) return false

		return try {
			val jsonContent = file.readText()
			if (jsonContent.trim().isEmpty()) false
			else {
				val container: StorageContainer = gson.fromJson(jsonContent, StorageContainer::class.java)
				container.salt.isNotBlank() && container.encrypted_data.isNotBlank()
			}
		} catch (e: Exception) {
			false
		}
	}
	/**
	 * Deletes the vault file. Reserved for the explicit, user-confirmed local reset
	 * ([LocalVaultReset]); it must never be called as an implicit "repair" of a file
	 * that merely failed to open.
	 *
	 * @param inputFile Path to the encrypted data file
	 */
	fun deleteDataFile(inputFile: String) {
		val file = File(inputFile)
		if (file.exists()) {
			file.delete()
			Log.d("SecureStorage", "Data file deleted by explicit local reset")
		}
	}
	/**
	 * Re-saves [entries] with an already derived [combinedKey] (the session key).
	 *
	 * The original container salt is read back and written unchanged: altering it would
	 * make the password-based path derive a different key later. Refuses before any
	 * crypto or file write when the vault is not open.
	 */
	fun saveEncryptedWithKey(
		entries: List<PasswordEntry>,
		combinedKey: ByteArray,
		outputFile: String
	) {
		VaultOpenTracker.requireOpenForWrite(outputFile)
		val stored = readContainer(outputFile)
		if (stored.salt.isBlank()) {
			// No original salt to preserve. Writing would produce a vault the password
			// path cannot open, so fail closed instead of creating an unreadable file.
			throw IllegalStateException("Cannot re-save with a key: the vault has no salt")
		}
		val salt = CryptoService.saltOf(
			CryptoService.EncryptedContainer(stored.salt, stored.encrypted_data)
		)
		val plainJson = gson.toJson(entries.map { it.toDict() })
		val encrypted = CryptoService.encryptToContainer(plainJson, combinedKey, salt)
		File(outputFile).writeText(
			gson.toJson(StorageContainer(encrypted.salt, encrypted.encryptedData))
		)
	}

	/**
	 * Creates a vault file with a caller-supplied key and salt. Refuses before any crypto or file
	 * write when the vault is not open for writing.
	 */
	fun createEncryptedWithKey(
		entries: List<PasswordEntry>,
		combinedKey: ByteArray,
		outputFile: String,
		salt: ByteArray
	) {
		VaultOpenTracker.requireOpenForWrite(outputFile)
		val plainJson = gson.toJson(entries.map { it.toDict() })
		val encrypted = CryptoService.encryptToContainer(plainJson, combinedKey, salt)
		File(outputFile).writeText(
			gson.toJson(StorageContainer(encrypted.salt, encrypted.encryptedData))
		)
	}
}