package com.swordfish.lemuroid.app.tv.main

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Opens the TV home however the app was started, so the phone screens never show up on a TV. */
class TVLauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Already open: go back to where you were (a download, a game) instead of starting over at the home screen
        if (!isTaskRoot) {
            finish()
            return
        }
        startActivity(
            Intent(this, MainTVActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }
}
