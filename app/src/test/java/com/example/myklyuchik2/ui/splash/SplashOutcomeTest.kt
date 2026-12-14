package com.example.myklyuchik2.ui.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the commit-3 wrapper that carries the verified key out of the splash decision
 * table. No android imports. The fake probe counts invocations, so the short-circuit rows are
 * provably probe-free.
 */
class SplashOutcomeTest {

	/** Fake probe: returns [key] (possibly null) and records how often it was consulted. */
	private class Probe(private val key: ByteArray?) {
		var calls = 0
		fun invoke(): ByteArray? {
			calls++
			return key
		}
	}

	@Test fun storedNull_returnsVaultUnopenable_probeNeverRuns() {
		val probe = Probe(ByteArray(32) { 1 })
		assertEquals(SplashOutcome.VaultUnopenable, classifySplashOutcome("pw", null, true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun mismatch_returnsWrongPassword_probeNeverRuns() {
		val probe = Probe(ByteArray(32) { 1 })
		assertEquals(SplashOutcome.WrongPassword, classifySplashOutcome("abcd", "abce", true) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun matchNoVault_returnsNoVault_probeNeverRuns() {
		val probe = Probe(ByteArray(32) { 1 })
		assertEquals(SplashOutcome.NoVault, classifySplashOutcome("pw", "pw", false) { probe.invoke() })
		assertEquals(0, probe.calls)
	}

	@Test fun matchProbeReturnsKey_returnsUnlocked_probeRunsOnce() {
		val supplied = ByteArray(32) { 7 }
		val probe = Probe(supplied)
		val outcome = classifySplashOutcome("pw", "pw", true) { probe.invoke() }
		assertTrue(outcome is SplashOutcome.Unlocked)
		assertSame(supplied, (outcome as SplashOutcome.Unlocked).key)
		assertEquals(1, probe.calls)
	}

	@Test fun matchProbeReturnsNull_returnsVaultUnopenable_probeRunsOnce() {
		val probe = Probe(null)
		assertEquals(SplashOutcome.VaultUnopenable, classifySplashOutcome("pw", "pw", true) { probe.invoke() })
		assertEquals(1, probe.calls)
	}

	@Test fun unlockedIsSecretFreeAndIdentityBased() {
		val bytes = byteArrayOf(11, 22, 33)
		val a = SplashOutcome.Unlocked(bytes)
		assertEquals("Unlocked(keyRedacted)", a.toString())
		// Identity semantics: even the SAME array in two wrappers is not equal.
		assertNotEquals(a, SplashOutcome.Unlocked(bytes))
	}
}