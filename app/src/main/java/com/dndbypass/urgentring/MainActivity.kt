package com.dndbypass.urgentring

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.dndbypass.urgentring.ui.navigation.UrgentRingNavHost
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // targetSdk 35+ is always edge-to-edge; opt in explicitly so system bar icons get the
        // right contrast for light/dark mode. Each screen's Scaffold/TopAppBar applies insets.
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            UrgentRingTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    UrgentRingNavHost()
                }
            }
        }
    }
}
