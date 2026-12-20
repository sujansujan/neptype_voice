package com.neptype.voice.intent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.overlay.OverlayCoordinator

/**
 * Translucent zero-flash trampoline Activity so external apps, launchers, side-button remappers,
 * Tasker, MacroDroid, shortcuts, or deep links (neptype://overlay/show) can bring the floating
 * overlay forward cleanly without pulling NepType Voice's main UI to the front.
 */
class OverlayIntentActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
        finish()
        overridePendingTransition(0, 0)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        val modeOverride = NepaliMode.fromId(
            intent.getStringExtra(OverlayIntents.EXTRA_MODE)
                ?: intent.data?.getQueryParameter("mode")
        )
        val autoHideOverride = when {
            intent.hasExtra(OverlayIntents.EXTRA_AUTO_HIDE_AFTER_DICTATION) ->
                intent.getBooleanExtra(OverlayIntents.EXTRA_AUTO_HIDE_AFTER_DICTATION, false)
            intent.data?.getQueryParameter("autoHide") != null ->
                intent.data?.getQueryParameter("autoHide").equals("true", ignoreCase = true)
            else -> null
        }

        val resolvedAction = when (intent.action) {
            Intent.ACTION_VIEW -> when (intent.data?.pathSegments?.firstOrNull()?.lowercase()) {
                "hide" -> OverlayIntents.ACTION_HIDE_OVERLAY
                "toggle" -> OverlayIntents.ACTION_TOGGLE_OVERLAY
                "cycle", "mode" -> OverlayIntents.ACTION_CYCLE_MODE
                else -> OverlayIntents.ACTION_SHOW_OVERLAY
            }
            else -> intent.action ?: OverlayIntents.ACTION_SHOW_OVERLAY
        }

        when (resolvedAction) {
            OverlayIntents.ACTION_SHOW_OVERLAY ->
                OverlayCoordinator.showOverlayManually(applicationContext, modeOverride, autoHideOverride)

            OverlayIntents.ACTION_HIDE_OVERLAY ->
                OverlayCoordinator.hideOverlayManually(applicationContext)

            OverlayIntents.ACTION_TOGGLE_OVERLAY ->
                OverlayCoordinator.toggleOverlayManually(applicationContext, modeOverride, autoHideOverride)

            OverlayIntents.ACTION_CYCLE_MODE -> {
                val next = OverlayCoordinator.cycleMode(applicationContext)
                Toast.makeText(applicationContext, "NepType mode: ${next.displayName}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
