package com.example.myklyuchik2.session

import android.os.SystemClock

/**
 * Wall-clock independent time source. [SystemClock.elapsedRealtime] keeps
 * counting while the device sleeps, which is what background/foreground
 * intervals need to measure.
 */
class AndroidClock : Clock {
	override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
}
