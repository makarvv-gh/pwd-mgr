package com.example.myklyuchik2.data.storage

import com.example.myklyuchik2.data.model.PasswordEntry
import com.google.gson.JsonParseException
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Raised when an EXISTING vault file cannot be opened: wrong master password,
 * HMAC verification failure, corrupted ciphertext, malformed container, missing
 * salt, or an I/O / crypto failure while reading it.
 *
 * The message is a fixed, secret-free string. It is never shown to the user and
 * never logged; the cause is attached for debugging only.
 */
class VaultOpenException(cause: Throwable? = null) :
	Exception("The vault file could not be opened", cause)

/** Why the vault is blocked. Both reasons offer the same two recovery choices. */
enum class VaultBlockReason {
	/** An existing vault file exists but could not be decrypted/parsed. */
	OPEN_FAILED,

	/** Vault file present but the install marker is missing (reinstall/restore). */
	ORPHANED_VAULT
}

/**
 * Outcome of the last attempt to open the vault in this process.
 *
 * Deliberately free of Android types so the write-gate rule stays JVM-testable.
 */
sealed interface VaultOpenState {

	/** No vault has been opened yet in this process (fresh install / no data file). */
	data object NotOpened : VaultOpenState

	/** The existing vault was opened successfully. */
	data object Opened : VaultOpenState

	/** An existing vault is present but must not be read or written. */
	data class Blocked(val reason: VaultBlockReason) : VaultOpenState
}

/**
 * Runs the read of an ALREADY EXISTING vault file and converts every failure into
 * [VaultOpenException]. It never returns an empty list to hide a failure: an empty
 * result can only come from [read] itself, i.e. a genuinely empty decrypted vault.
 */
object VaultOpenReader {

	fun openExisting(read: () -> List<PasswordEntry>): List<PasswordEntry> {
		return try {
			read()
		} catch (e: VaultOpenException) {
			throw e
		} catch (e: IOException) {
			throw VaultOpenException(e)
		} catch (e: SecurityException) {
			throw VaultOpenException(e)
		} catch (e: JsonParseException) {
			throw VaultOpenException(e)
		} catch (e: IllegalArgumentException) {
			throw VaultOpenException(e)
		} catch (e: GeneralSecurityException) {
			throw VaultOpenException(e)
		} catch (e: Exception) {
			throw VaultOpenException(e)
		}
	}
}

/**
 * Central write-gate for every vault mutation (add/edit/delete/import/rekey).
 *
 * Writing is allowed only when there is no vault file yet (legitimate first entry
 * creation) or when the existing vault was opened successfully in this process.
 * A [VaultOpenState.Blocked] state — or a vault file that exists but was never
 * opened — always refuses, so a write can never clobber a vault that merely failed
 * to open.
 */
object VaultWriteGuard {

	fun mayWrite(state: VaultOpenState, vaultFileExists: Boolean): Boolean = when (state) {
		VaultOpenState.Opened -> true
		is VaultOpenState.Blocked -> false
		VaultOpenState.NotOpened -> !vaultFileExists
	}
}
