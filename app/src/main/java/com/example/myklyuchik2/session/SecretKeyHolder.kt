package com.example.myklyuchik2.session

import java.io.Closeable

/**
 * Sole owner of a vault key.
 *
 * Takes ownership of [key] without copying it, so [close] zeroizes exactly the
 * array the caller handed over: the caller must not keep or reuse that reference.
 *
 * Deliberately not a data class — generated equals/hashCode/toString would
 * either leak or compare key bytes.
 */
class SecretKeyHolder(private val key: ByteArray) : Closeable {

	@Volatile
	private var closed = false

	val isClosed: Boolean
		get() = closed

	/**
	 * Runs [block] with the live key. Holds the monitor so [close] cannot zeroize
	 * the array while the caller is still using it.
	 */
	@Synchronized
	fun <T> withKey(block: (ByteArray) -> T): T {
		check(!closed) { "SecretKeyHolder is closed" }
		return block(key)
	}

	/** Zeroizes the key. Idempotent. */
	@Synchronized
	override fun close() {
		if (closed) return
		closed = true
		key.fill(0)
	}

	override fun toString(): String = "SecretKeyHolder(closed=$closed)"
}
