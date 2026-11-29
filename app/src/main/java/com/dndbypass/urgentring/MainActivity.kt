package com.dndbypass.urgentring

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dndbypass.urgentring.billing.BillingManager
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.locationshare.family.FamilyListener
import com.dndbypass.urgentring.ui.navigation.UrgentRingNavHost
import kotlinx.coroutines.launch
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

class MainActivity : ComponentActivity() {

    // Set when another surface (the Quick Settings tile) asks to land on a specific screen;
    // the nav host consumes it once and clears it.
    private var pendingDestination by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // targetSdk 35+ is always edge-to-edge; opt in explicitly so system bar icons get the
        // right contrast for light/dark mode. Each screen's Scaffold/TopAppBar applies insets.
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only on a fresh start: after a configuration change the back stack already holds it.
        if (savedInstanceState == null) pendingDestination = intent?.getStringExtra(EXTRA_OPEN_DESTINATION)
        // In the foreground Android allows (re)starting the family-push listener, if any pairing needs it.
        AppCoroutineScope.io.launch { FamilyListener.sync(applicationContext) }
        // Membership: verify the Play subscription (if any) with the server and refresh the plan.
        // Throttled inside; does nothing while no server is configured.
        if (savedInstanceState == null) {
            AppCoroutineScope.io.launch { BillingManager.get(applicationContext).onAppStart() }
        }
        setContent {
            UrgentRingTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    UrgentRingNavHost(
                        pendingDestination = pendingDestination,
                        onPendingDestinationHandled = { pendingDestination = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_OPEN_DESTINATION)?.let { pendingDestination = it }
    }

    companion object {
        private const val EXTRA_OPEN_DESTINATION = "com.dndbypass.urgentring.extra.OPEN_DESTINATION"
        const val DESTINATION_PERMISSIONS = "permissions"
        const val DESTINATION_FAMILY = "family"

        /** Opens the app (reusing its task if already running) on the Permissions setup screen. */
        fun openPermissionsIntent(context: Context): Intent = openDestinationIntent(context, DESTINATION_PERMISSIONS)

        /** Opens the app on the Family push screen (from the listener's ongoing notification). */
        fun openFamilyIntent(context: Context): Intent = openDestinationIntent(context, DESTINATION_FAMILY)

        private fun openDestinationIntent(context: Context, destination: String): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(EXTRA_OPEN_DESTINATION, destination)
            }
    }
}
