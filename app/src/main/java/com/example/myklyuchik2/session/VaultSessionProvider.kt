package com.example.myklyuchik2.session

/**
 * Process-scoped holder for the one [VaultSession].
 *
 * `by lazy` is synchronized by default, so the first access builds a single
 * session that survives configuration changes and dies with the process — no
 * Context, no Application subclass, no DI framework.
 *
 * Wired in Step 3b-2b: MainViewModel.loadEntries is the sole caller of
 * [VaultSession.onUnlocked]; blockVault and confirmVaultReset lock and zeroize it.
 * Tests must construct [VaultSession] directly so no global state is shared
 * between them.
 */
object VaultSessionProvider {
	val session: VaultSession by lazy { VaultSession(AndroidClock()) }
}
