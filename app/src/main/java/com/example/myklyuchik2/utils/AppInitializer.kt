// File: AppInitializer.kt
package com.example.myklyuchik2.utils

import android.content.Context
import android.util.Log
import java.io.File
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.DataState


object AppInitializer {

	private val installMarkerFileName = "1st_install_marker"
	private const val dataFileName = "passwords.enc"

	/**
	 * Determines the current data state by checking the existence of both data and marker files.
	 *
	 * Deliberately free of side effects: it never deletes or rewrites anything. Reporting a
	 * state is not authorisation to destroy a vault — the blocking recovery screen decides,
	 * and the only destructive path is the explicit user-confirmed reset ([LocalVaultReset]).
	 *
	 * @param context Android context
	 * @return DataState representing the current state of data files
	 */
	fun determineDataState(context: Context): DataState {
		val markerFile = File(context.noBackupFilesDir, installMarkerFileName)
		val dataFile = File(context.filesDir, dataFileName)

		return when {
			// Vault without marker: found after a reinstall / restore. Nothing is deleted;
			// the app shows the blocking vault-recovery screen.
			dataFile.exists() && !markerFile.exists() -> {
				Log.d("AppInitializer", "Vault present but the install marker is missing: recovery required")
				DataState.SpuriousData
			}
			// First-time use: neither file exists
			!dataFile.exists() && !markerFile.exists() -> {
				Log.d("AppInitializer", "First-time use: neither file exists")
				DataState.FirstTimeUse
			}
			// No data yet: marker exists but the data file hasn't been created
			// (master password was set, but no entries were entered or imported)
			!dataFile.exists() && markerFile.exists() -> {
				Log.d("AppInitializer", "No data yet: marker exists, data file missing")
				DataState.NoDataYet
			}
			// Normal use: both files exist
			else -> {
				if (SecureStorage.hasValidData(dataFile.absolutePath)) {
					Log.d("AppInitializer", "Normal use: both files exist")
				} else {
					// The container is structurally broken. It is NOT deleted: the load path
					// reports a vault-open failure and the app blocks instead.
					Log.d("AppInitializer", "Vault container is malformed: recovery required")
				}
				DataState.NormalUse
			}
		}
	}

	fun isFirstUse(context: Context): Boolean {
		val markerFile = File(context.noBackupFilesDir, installMarkerFileName)
		return !markerFile.exists()
	}

	fun markAppInitialized(context: Context) {
		val markerFile = File(context.noBackupFilesDir, installMarkerFileName)
		if (!markerFile.exists()) {
			markerFile.parentFile?.mkdirs()
			markerFile.createNewFile()
		}
	}

	fun clearInstallMarker(context: Context) {
		val markerFile = File(context.noBackupFilesDir, installMarkerFileName)
		if (markerFile.exists()) {
			markerFile.delete()
		}
	}

	fun isDataValid(context: Context): Boolean {
		return when(determineDataState(context)) {
			DataState.NormalUse -> true
			else -> false
		}
	}
}
