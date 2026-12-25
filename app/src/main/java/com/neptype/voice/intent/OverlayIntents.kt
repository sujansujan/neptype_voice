package com.neptype.voice.intent

object OverlayIntents {
    const val ACTION_SHOW_OVERLAY = "com.neptype.voice.ACTION_SHOW_OVERLAY"
    const val ACTION_HIDE_OVERLAY = "com.neptype.voice.ACTION_HIDE_OVERLAY"
    const val ACTION_TOGGLE_OVERLAY = "com.neptype.voice.ACTION_TOGGLE_OVERLAY"
    const val ACTION_CYCLE_MODE = "com.neptype.voice.ACTION_CYCLE_MODE"

    /** Optional string extra: "mixed", "pure", "romanized", or "english" */
    const val EXTRA_MODE = "extra_mode"

    /** Optional boolean extra: hide overlay automatically after one dictation */
    const val EXTRA_AUTO_HIDE_AFTER_DICTATION = "extra_auto_hide_after_dictation"
}
