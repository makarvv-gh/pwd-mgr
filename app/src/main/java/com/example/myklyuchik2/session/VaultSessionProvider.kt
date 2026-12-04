package com.example.myklyuchik2.session

/**
 * Process-scoped holder for the one [VaultSession].
 *
 * `by lazy` is synchronized by default, so the first access builds a single
 * session that survives configuration changes and dies with the process — no
 * Context, no Application subclass, no DI framework.
 *
 * Not referenced by the app yet: wiring the session in as the single owner of the
 * vault key is a later step. Tests must construct [VaultSession] directly so no
 * global state is shared between them.
 */
object VaultSessionProvider {
	val session: VaultSession by lazy { VaultSession(AndroidClock()) }
}
