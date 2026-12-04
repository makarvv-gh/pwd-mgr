package com.example.myklyuchik2

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.navigation.compose.rememberNavController
import com.example.myklyuchik2.data.storage.DataState
import com.example.myklyuchik2.ui.csvexport.CsvPendingExport
import com.example.myklyuchik2.ui.csvimport.CsvPendingImport
import com.example.myklyuchik2.ui.navigation.AppNavHost
import com.example.myklyuchik2.ui.navigation.LaunchDestination
import com.example.myklyuchik2.ui.theme.MyKlyuchikTheme
import com.example.myklyuchik2.utils.AppInitializer
import com.example.myklyuchik2.utils.Constants
import com.example.myklyuchik2.utils.SecureLockChecker

class MainActivity : FragmentActivity() {
	private var backPressCount = 0

	override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
		if (requestCode == Constants.CSV_IMPORT_REQUEST_CODE) {
			val uri = if (resultCode == RESULT_OK) data?.data else null
			CsvPendingImport.callback?.invoke(uri)
			return // в реестре для этого кода ничего не зарегистрировано
		} else if (requestCode == Constants.CSV_EXPORT_REQUEST_CODE) {  // Add this block
			val uri = if (resultCode == RESULT_OK) data?.data else null
			CsvPendingExport.callback?.invoke(uri)
			return
		}
		super.onActivityResult(requestCode, resultCode, data)
	}
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		// Handle back press using the correct OnBackPressedDispatcher API
		val callback = object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				if (backPressCount == 1) {
					finishAffinity() // Close the app
					backPressCount = 0
				} else {
					backPressCount++
					Toast.makeText(
						this@MainActivity,
						R.string.press_back_again_to_exit,
						Toast.LENGTH_SHORT
					).show()
				}
			}
		}

		onBackPressedDispatcher.addCallback(this, callback)

		// Determine the current data state
		val dataState = AppInitializer.determineDataState(this)

		// First-time setup is gated on an OS-level secure lock screen (PIN, pattern or
		// password). Without one the master password would be the single barrier
		// protecting the vault, so the app refuses to configure and stops instead
		// of trying to guide the user through the system settings.
		// Both first-time states go through this gate: a fresh install and a wiped /
		// spurious data file both end up configuring a master password from scratch.
		// A vault file WITHOUT the install marker (reinstall / restore) is NOT treated as
		// first-time use any more: nothing is deleted, the blocking recovery screen is
		// shown and only an explicit, confirmed user action may remove the file.
		val launchDestination = when (dataState) {
			DataState.FirstTimeUse ->
				if (SecureLockChecker.isSecureLockEnabled(this)) {
					LaunchDestination.FirstTimeSetup
				} else {
					LaunchDestination.SecureLockRequired
				}

			DataState.SpuriousData -> LaunchDestination.VaultRecovery

			DataState.NormalUse, DataState.NoDataYet -> LaunchDestination.Splash
		}

		setContent {
			MyKlyuchikTheme {
				Surface(
					modifier = Modifier.fillMaxSize(),
					color = MaterialTheme.colorScheme.background
				) {
					// ✅ Initialize navController here
					val navController = rememberNavController()

					AppNavHost(
						navController = navController,
						launchDestination = launchDestination
					)
				}
			}
		}

		// NOTE: the install marker is NOT created here anymore. It is created only
		// after the user has actually set a master password in FirstTimeSetupScreen
		// (or saved/imported the first entry). Creating it at launch time would make
		// an abandoned first-time setup look like an initialized app and leave stale
		// biometric-key aliases behind.
	}
}
