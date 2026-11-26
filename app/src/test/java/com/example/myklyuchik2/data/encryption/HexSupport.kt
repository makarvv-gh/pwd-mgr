package com.example.myklyuchik2.data.encryption

/**
 * Hex helpers for the Step 2 golden fixtures. Test-only: the production code never sees a
 * hex string, it deals in raw bytes.
 */
internal fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

internal fun String.toHexBytes(): ByteArray {
	require(length % 2 == 0) { "hex fixture must have an even length: ${length}" }
	return ByteArray(length / 2) { index ->
		substring(index * 2, index * 2 + 2).toInt(16).toByte()
	}
}
