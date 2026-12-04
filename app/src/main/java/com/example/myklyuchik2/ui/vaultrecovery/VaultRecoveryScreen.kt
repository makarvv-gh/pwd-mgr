package com.example.myklyuchik2.ui.vaultrecovery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.myklyuchik2.R
import com.example.myklyuchik2.data.storage.VaultBlockReason
import com.example.myklyuchik2.ui.main.MainViewModel

/**
 * Blocking recovery screen for an existing vault that must not be touched.
 *
 * Used by two hosts (the launch-time orphan route and `MainScreen`'s in-place
 * short-circuit) so the wording and the rules are identical:
 * - nothing editable and no navigation target is composed behind it;
 * - back is consumed and the screen has no dismiss path;
 * - the two choices are "leave" (preserves everything) and "delete and start fresh"
 *   (a second explicit confirmation before anything is deleted);
 * - no "continue with empty vault", no automatic reset, no exception details.
 *
 * @param viewModel owner of the vault-open state and of the confirmed reset.
 * @param reason which blocking condition is being shown.
 * @param onExit leaves the app after the user chose to keep the files, or after a
 * successful reset; the caller finishes the activity/task.
 */
@Composable
fun VaultRecoveryScreen(
	viewModel: MainViewModel,
	reason: VaultBlockReason,
	onExit: () -> Unit,
	modifier: Modifier = Modifier
) {
	var showDeleteConfirmation by remember { mutableStateOf(false) }
	var isResetting by remember { mutableStateOf(false) }
	var resetFailed by remember { mutableStateOf(false) }

	// Non-cancelable: back must not dismiss the blocking state.
	BackHandler(enabled = true) { /* intentionally ignored */ }

	Surface(modifier = modifier.fillMaxSize()) {
		Column(
			modifier = Modifier
				.fillMaxSize()
				.verticalScroll(rememberScrollState())
				.padding(24.dp),
			horizontalAlignment = Alignment.CenterHorizontally,
			verticalArrangement = Arrangement.Center
		) {
			Icon(
				imageVector = Icons.Default.Lock,
				contentDescription = stringResource(R.string.vault_recovery_icon_description),
				modifier = Modifier.size(64.dp),
				tint = MaterialTheme.colorScheme.error
			)
			Spacer(modifier = Modifier.height(24.dp))

			Text(
				text = stringResource(
					if (reason == VaultBlockReason.ORPHANED_VAULT) {
						R.string.vault_recovery_orphan_title
					} else {
						R.string.vault_recovery_open_failed_title
					}
				),
				style = MaterialTheme.typography.titleLarge,
				textAlign = TextAlign.Center
			)
			Spacer(modifier = Modifier.height(12.dp))

			Text(
				text = stringResource(
					if (reason == VaultBlockReason.ORPHANED_VAULT) {
						R.string.vault_recovery_orphan_message
					} else {
						R.string.vault_recovery_open_failed_message
					}
				),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
				textAlign = TextAlign.Center
			)

			if (resetFailed) {
				Spacer(modifier = Modifier.height(12.dp))
				Text(
					text = stringResource(R.string.vault_recovery_reset_failed),
					style = MaterialTheme.typography.bodyMedium,
					color = MaterialTheme.colorScheme.error,
					textAlign = TextAlign.Center
				)
			}

			Spacer(modifier = Modifier.height(32.dp))

			Button(
				onClick = onExit,
				enabled = !isResetting,
				modifier = Modifier.fillMaxWidth()
			) {
				Text(stringResource(R.string.vault_recovery_exit))
			}
			Spacer(modifier = Modifier.height(12.dp))
			OutlinedButton(
				onClick = { showDeleteConfirmation = true },
				enabled = !isResetting,
				colors = ButtonDefaults.outlinedButtonColors(
					contentColor = MaterialTheme.colorScheme.error
				),
				modifier = Modifier.fillMaxWidth()
			) {
				Text(stringResource(R.string.vault_recovery_delete))
			}

			if (isResetting) {
				Spacer(modifier = Modifier.height(24.dp))
				CircularProgressIndicator()
			}
		}
	}

	if (showDeleteConfirmation) {
		// Second, explicit confirmation: the only cancelable surface on this screen.
		AlertDialog(
			onDismissRequest = { if (!isResetting) showDeleteConfirmation = false },
			icon = {
				Icon(
					imageVector = Icons.Default.Lock,
					contentDescription = null,
					tint = MaterialTheme.colorScheme.error
				)
			},
			title = { Text(stringResource(R.string.vault_recovery_delete_confirm_title)) },
			text = { Text(stringResource(R.string.vault_recovery_delete_confirm_message)) },
			confirmButton = {
				TextButton(
					onClick = {
						isResetting = true
						resetFailed = false
						viewModel.confirmVaultReset { success ->
							showDeleteConfirmation = false
							if (success) {
								// Keep the screen blocked while the activity finishes, so no
								// editable screen can flash up with the reset state.
								onExit()
							} else {
								isResetting = false
								resetFailed = true
							}
						}
					},
					colors = ButtonDefaults.textButtonColors(
						contentColor = MaterialTheme.colorScheme.error
					)
				) {
					Text(stringResource(R.string.vault_recovery_delete_confirm_action))
				}
			},
			dismissButton = {
				TextButton(
					onClick = { showDeleteConfirmation = false },
					enabled = !isResetting
				) {
					Text(stringResource(R.string.vault_recovery_delete_cancel))
				}
			}
		)
	}
}
