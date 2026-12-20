package com.neptype.voice.intent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.overlay.OverlayCoordinator

/**
 * BroadcastReceiver entry point for Tasker, MacroDroid, Termux, or ADB:
 * adb shell am broadcast -a com.neptype.voice.ACTION_SHOW_OVERLAY -n com.neptype.voice/.intent.OverlayIntentReceiver
 */
class OverlayIntentReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val modeOverride = NepaliMode.fromId(intent.getStringExtra(OverlayIntents.EXTRA_MODE))
        val autoHideOverride = if (intent.hasExtra(OverlayIntents.EXTRA_AUTO_HIDE_AFTER_DICTATION)) {
            intent.getBooleanExtra(OverlayIntents.EXTRA_AUTO_HIDE_AFTER_DICTATION, false)
        } else {
            null
        }

        when (action) {
            OverlayIntents.ACTION_SHOW_OVERLAY ->
                OverlayCoordinator.showOverlayManually(context.applicationContext, modeOverride, autoHideOverride)

            OverlayIntents.ACTION_HIDE_OVERLAY ->
                OverlayCoordinator.hideOverlayManually(context.applicationContext)

            OverlayIntents.ACTION_TOGGLE_OVERLAY ->
                OverlayCoordinator.toggleOverlayManually(context.applicationContext, modeOverride, autoHideOverride)

            OverlayIntents.ACTION_CYCLE_MODE -> {
                val next = OverlayCoordinator.cycleMode(context.applicationContext)
                Toast.makeText(context.applicationContext, "NepType mode: ${next.displayName}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
