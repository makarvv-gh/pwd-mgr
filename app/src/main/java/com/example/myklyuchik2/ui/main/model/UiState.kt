package com.example.myklyuchik2.ui.main.model

import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.VaultBlockReason
import com.example.myklyuchik2.data.storage.VaultOpenState

data class UiState(
	val isLoading: Boolean = false,
	val error: String? = null,
	val allEntries: List<PasswordEntry> = emptyList(),
	val filteredEntries: List<PasswordEntry> = emptyList(),
	val filters: Filters = Filters(),
	val showFilterSheet: Boolean = false,
	val showSettingsDialog: Boolean = false,
	val entryToEdit: PasswordEntry? = null,
	/**
	 * Outcome of the last vault-open attempt in this process. This is the single
	 * source of truth consulted by both the UI and every write path: while it is
	 * [VaultOpenState.Blocked] nothing may be read from or written to the vault.
	 */
	val vaultOpen: VaultOpenState = VaultOpenState.NotOpened
) {
	/** True while an existing vault is present but must not be touched. */
	val isVaultBlocked: Boolean get() = vaultOpen is VaultOpenState.Blocked

	/** Why the vault is blocked, or null when it is not. */
	val vaultBlockReason: VaultBlockReason?
		get() = (vaultOpen as? VaultOpenState.Blocked)?.reason

	data class Filters(
		val searchQuery: String = "",
		val tagFilters: List<String> = emptyList()
	)
}
