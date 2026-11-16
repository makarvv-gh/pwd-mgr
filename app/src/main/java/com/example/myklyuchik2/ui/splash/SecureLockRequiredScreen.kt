package com.example.myklyuchik2.ui.splash

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.myklyuchik2.R
import com.example.myklyuchik2.ui.theme.MyKlyuchikTheme
import com.example.myklyuchik2.utils.SecureLockChecker

/**
 * Terminal screen shown when first-time setup is attempted on a device without a secure
 * lock screen (PIN, pattern or password).
 *
 * The app does not deep-link the user into the system settings on purpose: it explains
 * what is required and offers a single way out — closing the app. See
 * [com.example.myklyuchik2.MainActivity] for the check that leads here.
 *
 * @param onExit closes the app (the "Exit" button).
 * @param onSecureLockEnabled called if a secure lock screen appears after the screen has
 * already been displayed (e.g. the user went to the system Settings and came back).
 */
@Composable
fun SecureLockRequiredScreen(
	modifier: Modifier = Modifier,
	onExit: () -> Unit,
	onSecureLockEnabled: () -> Unit = {}
) {
	val context = LocalContext.current

	// Re-evaluate on every return to the foreground: the user may have enabled a lock
	// screen in the system Settings while this screen was in the background.
	LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
		if (SecureLockChecker.isSecureLockEnabled(context)) {
			onSecureLockEnabled()
		}
	}

	// Back has no meaningful destination here, so it behaves exactly like "Exit".
	BackHandler { onExit() }

	Column(
		modifier = modifier
			.fillMaxSize()
			.padding(horizontal = 24.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.Center
	) {
		Image(
			painter = painterResource(id = R.drawable.splash200),
			contentDescription = stringResource(R.string.secure_lock_required_logo_description),
			modifier = Modifier.size(90.dp)
		)
		Spacer(modifier = Modifier.height(24.dp))

		Text(
			text = stringResource(R.string.secure_lock_required_message),
			style = MaterialTheme.typography.bodyLarge,
			textAlign = TextAlign.Center
		)
		Spacer(modifier = Modifier.height(12.dp))
		Text(
			text = stringResource(R.string.secure_lock_required_biometric_hint),
			style = MaterialTheme.typography.bodyMedium,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			textAlign = TextAlign.Center
		)
		Spacer(modifier = Modifier.height(32.dp))

		Button(
			onClick = onExit,
			modifier = Modifier.fillMaxWidth(0.6f)
		) {
			Text(stringResource(R.string.secure_lock_required_exit))
		}
	}
}

@Preview(showBackground = true)
@Composable
private fun SecureLockRequiredScreenPreview() {
	MyKlyuchikTheme {
		SecureLockRequiredScreen(onExit = {})
	}
}
