package com.example.myklyuchik2.session

/**
 * Monotonic time source for lock/timeout decisions.
 *
 * An interface so [VaultSession] can be driven by a fake clock in plain JVM
 * tests. Nothing in this package touches android.os except [AndroidClock].
 */
interface Clock {
	fun elapsedRealtime(): Long
}
