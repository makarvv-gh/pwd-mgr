package com.example.myklyuchik2.ui.main

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.LocalVaultReset
import com.example.myklyuchik2.data.storage.SecurePasswordStorage
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultBlockReason
import com.example.myklyuchik2.data.storage.VaultOpenException
import com.example.myklyuchik2.data.storage.VaultOpenState
import com.example.myklyuchik2.data.storage.VaultWriteGuard
import com.example.myklyuchik2.data.storage.VaultOpenTracker
import com.example.myklyuchik2.R
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.session.LoadGate
import com.example.myklyuchik2.session.LockReason
import com.example.myklyuchik2.session.UnlockMethod
import com.example.myklyuchik2.session.VaultState
import com.example.myklyuchik2.session.VaultSessionProvider
import com.example.myklyuchik2.ui.main.model.UiEvent
import com.example.myklyuchik2.ui.main.model.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Internal signal: the session locked while a load was in flight. Never a vault-open failure. */
private class SessionLockedException : Exception("The session locked during the load")

// ==================== ViewModel ====================
class MainViewModel private constructor(
	private val context: Context,
	private val assetManager: AssetManager
) : ViewModel() {

	companion object {
		/**
		 * Single shared instance. MainActivity's AppNavHost and MainScreen used to
		 * create SEPARATE MainViewModel instances (each viewModel() call without a
		 * key created its own entry in the Activity's ViewModelStore). The import
		 * updated one copy while the visible screen observed another — exactly the
		 * "entries appear only after relaunch" symptom. A process-wide singleton
		 * guarantees every screen observes the same state.
		 */
		@Volatile
		private var instance: MainViewModel? = null

		fun getInstance(context: Context, assetManager: AssetManager): MainViewModel {
			return instance ?: synchronized(this) {
				instance ?: MainViewModel(
					context.applicationContext,
					assetManager
				).also { instance = it }
			}
		}
	}

	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()

	private val _events = kotlinx.coroutines.channels.Channel<UiEvent>()
	val events = _events.receiveAsFlow()

	private val _lockEvents = kotlinx.coroutines.channels.Channel<LockReason>(
		kotlinx.coroutines.channels.Channel.BUFFERED
	)
	val lockEvents = _lockEvents.receiveAsFlow()

	private val dataPath: String by lazy {
		File(context.filesDir, "passwords.enc").absolutePath
	}

	private val tempJsonPath: String by lazy {
		File(context.filesDir, "temp.json").absolutePath
	}

	init {
		// NOTE: loadEntries() is deliberately NOT called here. The singleton is
		// created eagerly by AppNavHost before the master password has been
		// entered/verified; loading at construction time set isLoading = true
		// and then bailed out early (decryptPassword() returns null before
		// authentication / on first use), leaving the spinner running forever.
		// Loading is triggered explicitly from MainScreen when it becomes visible.
	}

	fun loadEntries() {
		if (!LoadGate.mayAttemptLoad(
				VaultSessionProvider.session.state.value,
				VaultSessionProvider.session.lastLockReason,
				File(dataPath).exists()
			)
		) return
		viewModelScope.launch {
			_uiState.update { it.copy(isLoading = true) }
			val dataFile = File(dataPath)
			if (!dataFile.exists()) {
				// No vault file yet (first-time use, or the app was reset): here an empty
				// list is the legitimate "no data" answer, not a decryption error.
				setVaultOpenState(VaultOpenState.NotOpened)
				publishEntries(emptyList())
				return@launch
			}

			// Session-key path: while the session holds a verified key, open with it — no stored
			// password fetch and no PBKDF2. A lock racing this read is NOT a vault-open failure.
			val sessionState = VaultSessionProvider.session.state.value
			if (sessionState is VaultState.Unlocked) {
				try {
					val entries = withContext(Dispatchers.IO) {
						try {
							sessionState.key.withKey { k -> SecureStorage.loadEncryptedWithKey(dataPath, k) }
						} catch (e: IllegalStateException) {
							if (sessionState.key.isClosed) throw SessionLockedException() else throw e
						}
					}
					// A lock may have landed during the read. Only publish if we still hold the SAME
					// Unlocked instance: otherwise the lock already demoted the tracker and cleared
					// the lists, and re-opening here would allow writes with no key held.
					publishIfStillCurrent(entries, sessionState)
				} catch (e: SessionLockedException) {
					// Locked mid-read: stay locked, publish nothing, never a recovery screen.
					_uiState.update { it.copy(isLoading = false) }
				} catch (e: Exception) {
					blockVault(VaultBlockReason.OPEN_FAILED)
					VaultSessionProvider.session.lock(LockReason.INVALIDATED)
				}
				return@launch
			}

			val decryptedPassword = try {
				SecurePasswordStorage.getInstance(context).decryptPassword()
			} catch (e: Exception) {
				null
			}
			if (decryptedPassword == null) {
				// The stored master password cannot be retrieved, so the existing vault
				// cannot be opened: fail closed instead of showing an empty vault. No key can
				// exist for it either: make sure the session holds no stale one.
				blockVault(VaultBlockReason.OPEN_FAILED)
				VaultSessionProvider.session.lock(LockReason.INVALIDATED)
				return@launch
			}

			try {
				// Step 3b-1: derive the combined key ONCE from the container salt and open
				// the vault through the key-based path, then hand the verified key to the
				// session. The password-based wrapper derives exactly the same key, so this
				// changes no behaviour — it only captures custody. Salt decoding stays inside
				// CryptoService (session/* must not touch Base64).
				val containerFields = SecureStorage.readContainer(dataPath)
				val container = CryptoService.EncryptedContainer(
					containerFields.salt,
					containerFields.encrypted_data
				)
				val combinedKey = CryptoService.deriveKeyForContainer(container, decryptedPassword)
				val entries = SecureStorage.loadEncryptedWithKey(dataPath, combinedKey)
				// The token HMAC verified against this key, so the vault is genuinely open:
				// publish Unlocked BEFORE marking Opened, mirroring "opened => key held".
				VaultSessionProvider.session.onUnlocked(combinedKey, UnlockMethod.MASTER_PASSWORD)
				val adopted = VaultSessionProvider.session.state.value
				if (adopted is VaultState.Unlocked) {
					publishIfStillCurrent(entries, adopted)
				} else {
					_uiState.update { it.copy(isLoading = false) }
				}
			} catch (e: VaultOpenException) {
				blockVault(VaultBlockReason.OPEN_FAILED)
				VaultSessionProvider.session.lock(LockReason.INVALIDATED)
			} catch (e: Exception) {
				// Unexpected I/O or crypto failure on an EXISTING vault: still fail closed.
				blockVault(VaultBlockReason.OPEN_FAILED)
				VaultSessionProvider.session.lock(LockReason.INVALIDATED)
			}
		}
	}

	/** Single writer: tracker is the source of truth; UiState.vaultOpen is a projection. */
	private fun setVaultOpenState(state: VaultOpenState) {
		val next = LoadGate.nextOpenState(VaultOpenTracker.state, state)
		if (next == state) {
			when (state) {
				VaultOpenState.NotOpened -> VaultOpenTracker.markNotOpened()
				VaultOpenState.Opened -> VaultOpenTracker.markOpened()
				is VaultOpenState.Blocked -> VaultOpenTracker.markBlocked(state.reason)
			}
		}
		_uiState.update { it.copy(vaultOpen = VaultOpenTracker.state) }
	}
	/**
	 * Blocks every vault operation after an existing vault could not be opened. No
	 * exception text, password, key or decrypted data is kept or published.
	 */
	private fun blockVault(reason: VaultBlockReason) {
		// A blocked vault never keeps a live key: lock first so no window exists where
		// the tracker says Blocked while the session still offers the key. Idempotent
		// when the session was already Locked (the normal state before Step 3b lands).
		VaultSessionProvider.session.lock(LockReason.INVALIDATED)
		setVaultOpenState(VaultOpenState.Blocked(reason))
		_uiState.update {
			it.copy(
				isLoading = false,
				error = null,
				allEntries = emptyList(),
				filteredEntries = emptyList(),
				entryToEdit = null
			)
		}
	}

	/**
	 * Defensive entry point for the launch-time orphan check (vault file present but
	 * install marker missing). Nothing is deleted; the recovery screen decides.
	 */
	fun markVaultBlocked(reason: VaultBlockReason) {
		blockVault(reason)
	}

	/**
	 * Central write gate for every vault mutation (add/edit/delete/import/rekey).
	 * True only when no vault file exists yet, or when the existing vault was opened
	 * successfully in this process.
	 */
	fun mayWriteVault(): Boolean =
		VaultOpenTracker.mayWrite(dataPath)

	/**
	 * Runs [block] with the LIVE session key, or returns null when the session is not Unlocked.
	 * A lock racing the block surfaces as IllegalStateException from the holder and is treated as a
	 * REFUSAL, never as a vault-open failure: nothing is blocked, nothing is written.
	 * The key must never escape [block].
	 */
	fun <T> withSessionKey(block: (ByteArray) -> T): T? {
		val state = VaultSessionProvider.session.state.value
		if (state !is VaultState.Unlocked) return null
		return try {
			state.key.withKey(block)
		} catch (e: IllegalStateException) {
			null
		}
	}

	/** Refuses a write and reports it; returns true when the caller must stop. */
	private fun refusedBecauseVaultNotOpen(): Boolean {
		if (mayWriteVault()) return false
		// trySend: while the vault is blocked the recovery screen owns the UI, and no
		// collector should be able to suspend a coroutine waiting for a snackbar.
		_events.trySend(UiEvent.ShowError(context.getString(R.string.vault_write_refused_changes)))
		return true
	}

	/**
	 * Destructive local reset. Reachable ONLY from the confirmed dialog of the vault
	 * recovery screen; deletes the vault, the install marker and the stored master
	 * password (prefs + keystore alias), then clears all in-memory state.
	 *
	 * @param onFinished true when the app is in a clean first-time state and the
	 * caller may leave the app; false when a step failed and the app stays blocked.
	 */
	fun confirmVaultReset(onFinished: (Boolean) -> Unit) {
		viewModelScope.launch {
			val result = LocalVaultReset.resetAll(context)
			if (result.success) {
				VaultOpenTracker.reset()
				// A confirmed reset returns this process to a FIRST-USE state: the vault, the marker
				// and the stored password are all gone. The lock reason must therefore be
				// PROCESS_START, not MANUAL — otherwise LoadGate treats the wiped process as
				// post-auth-locked and refuses to open the freshly created vault, leaving the list
				// empty and every later write blocked until the process dies.
				VaultSessionProvider.session.lock(LockReason.PROCESS_START)
				_uiState.value = UiState()
			}
			onFinished(result.success)
		}
	}

	fun addEntry(entry: PasswordEntry) {
		viewModelScope.launch {
			if (refusedBecauseVaultNotOpen()) return@launch
			val current = _uiState.value.allEntries.toMutableList()
			current.add(0, entry)
			saveAndPersist(current)
			_events.send(UiEvent.NavigateBack)
		}
	}

	/*fun updateEntry(updated: PasswordEntry) {
		viewModelScope.launch {
			val current = _uiState.value.allEntries.toMutableList()
			val idx = current.indexOfFirst { it.id == updated.id }
			if (idx >= 0) {
				current[idx] = updated.copy()
				saveAndPersist(current)
			}
			_events.send(UiEvent.NavigateBack)
		}
	}*/

	fun deleteEntry(entry: PasswordEntry) {
		viewModelScope.launch {
			if (refusedBecauseVaultNotOpen()) return@launch
			val current = _uiState.value.allEntries.toMutableList()
			val removed = current.removeIf { it.id == entry.id }
			if (removed) saveAndPersist(current)
		}
	}

	/**
	 * Refreshes the session key after the master password changed on disk.
	 *
	 * The vault has already been re-encrypted under [newPassword]; the session must not keep
	 * the old key, or the next save would write a token the new password cannot open. The new
	 * key is verified against the container before it is adopted. On ANY failure the session
	 * is locked (never left stale): saveAndPersist then uses the password path, which reads
	 * the new stored password and writes correctly.
	 */
	suspend fun rekeyAfterPasswordChange(newPassword: String) {
		withContext(Dispatchers.IO) {
			if (VaultOpenTracker.isBlocked) {
				VaultSessionProvider.session.lock(LockReason.INVALIDATED)
				return@withContext
			}
			var key: ByteArray? = null
			try {
				val fields = SecureStorage.readContainer(dataPath)
				if (fields.salt.isBlank()) {
					// No vault file yet: nothing to rekey. Drop any held key.
					VaultSessionProvider.session.lock(LockReason.MANUAL)
					return@withContext
				}
				val container = CryptoService.EncryptedContainer(fields.salt, fields.encrypted_data)
				val derived = CryptoService.deriveKeyForContainer(container, newPassword)
				key = derived
				SecureStorage.loadEncryptedWithKey(dataPath, derived)
				VaultSessionProvider.session.onUnlocked(derived, UnlockMethod.MASTER_PASSWORD)
				key = null // adopted by the session; must not be zeroized here
			} catch (e: Exception) {
				VaultSessionProvider.session.lock(LockReason.INVALIDATED)
			} finally {
				key?.fill(0)
			}
		}
	}

	/**
	 * Sole unlock entry point. [key] must ALREADY have been verified against the vault container
	 * by the caller (the splash probe). Total ownership: this call either ADOPTS [key] into the
	 * session or ZEROIZES it — never both, never neither. There is no suspension point between
	 * entry and disposition, so a concurrent lock cannot strand the array.
	 *
	 * Refuses (and zeroizes [key]) while the vault is Blocked: re-authentication never bypasses
	 * the recovery screen. Returns true when the key was adopted. Performs no I/O.
	 */
	fun unlockWithKey(key: ByteArray, method: UnlockMethod): Boolean {
		if (VaultOpenTracker.isBlocked) {
			key.fill(0)
			return false
		}
		VaultSessionProvider.session.onUnlocked(key, method)
		setVaultOpenState(VaultOpenState.Opened)
		_uiState.update { it.copy(error = null) }
		return true
	}

	/**
	 * Screen-off hook (session policy v1). Main thread; no I/O and no coroutine.
	 *
	 * Reuses [LockReason.BACKGROUND_TIMEOUT] even though v1 triggers it from screen-off, not a
	 * background timeout: the enum value is kept so LockReason and its existing tests stay untouched.
	 */
	fun lockVaultForScreenOff() = lockVaultIfUnlocked(LockReason.BACKGROUND_TIMEOUT)

	private fun lockVaultIfUnlocked(reason: LockReason) {
		// Edge-only: no notice and no churn when already locked, so a Blocked vault is never disturbed.
		if (VaultSessionProvider.session.state.value !is VaultState.Unlocked) return
		VaultSessionProvider.session.lock(reason)
		setVaultOpenState(VaultOpenState.NotOpened)
		_uiState.update {
			it.copy(
				isLoading = false,
				error = null,
				allEntries = emptyList(),
				filteredEntries = emptyList(),
				entryToEdit = null,
				showFilterSheet = false,
				showSettingsDialog = false
			)
		}
		_lockEvents.trySend(reason)
	}

	/**
	 * Persists [entries] AND publishes them into [uiState].
	 *
	 * The session key is the ONLY write path: when the session does not hold a verified key the
	 * write is silently refused (no password fallback). After a lock the user is routed to
	 * re-authentication, so there is no write to perform.
	 */
	private suspend fun saveAndPersist(entries: List<PasswordEntry>) {
		// Belt and braces: no caller may reach the write primitive while the vault is
		// not open, so a failed open can never be persisted over the real file.
		if (!mayWriteVault()) return

		val state = VaultSessionProvider.session.state.value
		try {
			if (state is VaultState.Unlocked) {
				withContext(Dispatchers.IO) {
					state.key.withKey { key ->
						SecureStorage.saveEncryptedWithKey(entries, key, dataPath)
					}
				}
			} else {
				// No session key -> refuse. After a lock the user is routed to re-auth, so there is no
				// write to perform. Never fall back to a stored password.
				return
			}
		} catch (e: Exception) {
			// Refusal, a session locked mid-write, or an I/O failure: never crash, never
			// publish entries that were not persisted. No secret or exception text logged.
			Log.w("MainViewModel", "Vault write failed; state not updated")
			return
		}
		publishEntries(entries)
	}

	/**
	 * State-only refresh of [uiState]. The CSV import path persists the file
	 * itself (SecureStorage.saveEncryptedWithSalt, preserving the container salt),
	 * then calls this — previously saveAndReload also re-wrote the file with a
	 * different scheme, clobbering the freshly imported data.
	 */
	suspend fun saveAndReload(entries: List<PasswordEntry>) {
		// The callers write the file themselves, so a blocked vault must not reach the
		// shared state either — otherwise the UI would show entries that never loaded.
		if (!mayWriteVault()) return
		publishEntries(entries)
	}

	/**
	 * Publishes only while the session still holds the SAME Unlocked instance we read with.
	 * publishEntries joins, so a lock can land during it; the entries must not survive that lock.
	 */
	private suspend fun publishIfStillCurrent(entries: List<PasswordEntry>, expected: VaultState.Unlocked) {
		if (VaultSessionProvider.session.state.value !== expected) {
			_uiState.update { it.copy(isLoading = false) }
			return
		}
		setVaultOpenState(VaultOpenState.Opened)
		publishEntries(entries)
		if (VaultSessionProvider.session.state.value !== expected) {
			_uiState.update {
				it.copy(
					allEntries = emptyList(),
					filteredEntries = emptyList(),
					entryToEdit = null,
					isLoading = false
				)
			}
		}
	}

	private suspend fun publishEntries(entries: List<PasswordEntry>) {
		viewModelScope.launch {
			Log.d("MainViewModel", "Publishing ${entries.size} entries to UI state")
			_uiState.update {
				it.copy(
					isLoading = false,
					allEntries = entries,
					filteredEntries = applyFilters(entries, it.filters)
				)
			}
		}.join() // Ensure the state is published before returning so callers
		// (e.g. CSV import finishing its Activity) don't race the recomposition.
	}

	fun updateSearchQuery(query: String) {
		_uiState.update { state ->
			val newFilters = state.filters.copy(searchQuery = query)
			state.copy(
				filters = newFilters,
				filteredEntries = applyFilters(state.allEntries, newFilters)
			)
		}
	}

	fun updateTagFilter(tags: List<String>) {
		_uiState.update { state ->
			val newFilters = state.filters.copy(tagFilters = tags)
			state.copy(
				filters = newFilters,
				filteredEntries = applyFilters(state.allEntries, newFilters)
			)
		}
	}

	fun removeTagFilter(tag: String) {
		_uiState.update { state ->
			val newTags = state.filters.tagFilters - tag
			val newFilters = state.filters.copy(tagFilters = newTags)
			state.copy(
				filters = newFilters,
				filteredEntries = applyFilters(state.allEntries, newFilters)
			)
		}
	}

	fun clearFilters() {
		_uiState.update { state ->
			val newFilters = UiState.Filters()
			state.copy(
				filters = newFilters,
				filteredEntries = applyFilters(state.allEntries, newFilters)
			)
		}
	}

	fun toggleFilterSheet(show: Boolean) {
		_uiState.update { it.copy(showFilterSheet = show) }
	}

	fun toggleSettingsDialog(show: Boolean) {
		_uiState.update { it.copy(showSettingsDialog = show) }
	}

	fun setEntryToEdit(entry: PasswordEntry?) {
		_uiState.update { it.copy(entryToEdit = entry) }
	}

	private fun applyFilters(entries: List<PasswordEntry>, filters: UiState.Filters): List<PasswordEntry> {
		return entries.filter { entry ->
			val matchesSearch = filters.searchQuery.isBlank() ||
					entry.resourceName.contains(filters.searchQuery, ignoreCase = true) ||
					entry.login.contains(filters.searchQuery, ignoreCase = true)
			val matchesTags = filters.tagFilters.isEmpty() ||
					//filters.tagFilters.all { tag -> entry.tags.any { it.equals(tag, ignoreCase = true) } }
					filters.tagFilters.all { tag -> entry.tags.any { it.compareTo(tag, ignoreCase = true) == 0 } }
			matchesSearch && matchesTags
		}
	}

	/** Reports a CSV import failure through the shared event channel (snackbar). */
	suspend fun notifyCsvImportError(message: String) {
		_events.send(UiEvent.ShowError(message))
	}

	/** Reports a CSV import success through the shared event channel (snackbar). */
	suspend fun notifyCsvImportSuccess(message: String) {
		_events.send(UiEvent.ShowSuccess(message))
	}

	suspend fun getDecryptedPassword(): Result<String> {
		// While the vault is blocked no caller may obtain the key material: this is the
		// single choke point that starves every downstream read/write path.
		if (VaultOpenTracker.isBlocked) {
			return Result.failure(VaultOpenException())
		}
		// A locked session must not hand out the master password while a vault exists: a caller
		// could re-derive a key behind the session's back. The no-file case stays allowed (first
		// entry after setup or reset), mirroring the write guard's NotOpened+absent rule.
		if (VaultSessionProvider.session.state.value !is VaultState.Unlocked && File(dataPath).exists()) {
			return Result.failure(VaultOpenException())
		}
		val storage = SecurePasswordStorage.getInstance(context)
		return try {
			val decryptedPassword = storage.decryptPassword() ?: throw Exception("Password decryption failed")
			Result.success(decryptedPassword)
		} catch (e: Exception) {
			Result.failure(e)
		}
	}
	fun getContext(): Context = context
	// Factory для создания ViewModel с параметрами
	class Factory(
		private val context: Context,
		private val assetManager: AssetManager
	) : ViewModelProvider.Factory {
		@Suppress("UNCHECKED_CAST")
		override fun <T : ViewModel> create(modelClass: Class<T>): T {
			// Always hand out the process-wide singleton so every screen and the
			// CSV import path observe/mutate the SAME state.
			return MainViewModel.getInstance(context, assetManager) as T
		}
	}
}