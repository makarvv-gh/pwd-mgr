package com.example.myklyuchik2.ui.splash

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure splash decision table (Step 3b-3). No android imports: the
 * fake probe counts invocations so each row's short-circuit behaviour is verifiable.
 */
class SplashDecisionTest {

	/** Fake probe: records how many times it was consulted, always returns [result]. */
	private class Probe(private val result: Boolean) {
		var calls = 0
		fun invoke(): Boolean {
			calls++
			return result
		}
	}

	// Row 1: stored password unavailable -> VaultUnopenable, probe never runs.

	@Test fun storedNull_withVault() {
		val probe = Probe(true)
		assertEquals(SplashResult.VaultUnopenable, classifySplash("pw", null, true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun storedNull_noVault() {
		val probe = Probe(true)
		assertEquals(SplashResult.VaultUnopenable, classifySplash("pw", null, false) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun storedNull_blankTyped() {
		val probe = Probe(true)
		assertEquals(SplashResult.VaultUnopenable, classifySplash("", null, true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	// Row 2: mismatch (or blank typed) -> WrongPassword, probe never runs.

	@Test fun mismatch_sameLength() {
		val probe = Probe(true)
		assertEquals(SplashResult.WrongPassword, classifySplash("abcd", "abce", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun mismatch_differentLength() {
		val probe = Probe(true)
		assertEquals(SplashResult.WrongPassword, classifySplash("short", "muchlonger", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun blankTyped() {
		val probe = Probe(true)
		assertEquals(SplashResult.WrongPassword, classifySplash("", "x", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun whitespaceTyped() {
		val probe = Probe(true)
		assertEquals(SplashResult.WrongPassword, classifySplash("   ", "x", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun bothBlank() {
		val probe = Probe(true)
		assertEquals(SplashResult.WrongPassword, classifySplash("", "", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	// Row 3: match but no vault file -> NoVault, probe never runs.

	@Test fun match_noVault() {
		val probe = Probe(true)
		assertEquals(SplashResult.NoVault, classifySplash("pw", "pw", false) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	// Rows 4/5: match + file present -> the probe decides, exactly once.

	@Test fun match_probeTrue() {
		val probe = Probe(true)
		assertEquals(SplashResult.Success, classifySplash("pw", "pw", true) { probe.invoke() })
		assertEquals(1, probe.calls)
	}

	@Test fun match_probeFalse() {
		val probe = Probe(false)
		assertEquals(SplashResult.VaultUnopenable, classifySplash("pw", "pw", true) { probe.invoke() })
		assertEquals(1, probe.calls)
	}
}
