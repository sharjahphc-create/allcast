package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableLongStateOf
import com.example.service.UnifiedCastService
import com.example.ui.CastReceiverApp
import com.example.ui.theme.CastReceiverTheme

/**
 * Single Activity entry point supporting both Android Tablets (LAUNCHER) and
 * Android TV (LEANBACK_LAUNCHER).
 */
class MainActivity : ComponentActivity() {

    private val openPlayerToken = mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge dark cinema system bars
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        handleLaunchIntent(intent)

        setContent {
            CastReceiverTheme {
                CastReceiverApp(openPlayerRequestToken = openPlayerToken.longValue)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(UnifiedCastService.EXTRA_OPEN_PLAYER, false) == true) {
            openPlayerToken.longValue = System.currentTimeMillis()
        }
    }
}
