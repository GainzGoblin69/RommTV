package com.swordfish.lemuroid.app.tv.main

import android.graphics.BitmapFactory
import android.widget.FrameLayout
import androidx.lifecycle.lifecycleScope
import com.swordfish.lemuroid.app.shared.library.LibraryIndexScheduler
import com.swordfish.lemuroid.app.tv.romm.AppUpdater
import com.swordfish.lemuroid.app.tv.romm.RommSignInActivity
import com.swordfish.lemuroid.app.tv.romm.SplashView
import com.swordfish.lemuroid.lib.romm.RommSession
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.mobile.feature.shortcuts.ShortcutsGenerator
import com.swordfish.lemuroid.app.shared.GameInteractor
import com.swordfish.lemuroid.app.shared.game.BaseGameActivity
import com.swordfish.lemuroid.app.shared.game.GameLauncher
import com.swordfish.lemuroid.app.shared.main.BusyActivity
import com.swordfish.lemuroid.app.shared.main.GameLaunchTaskHandler
import com.swordfish.lemuroid.app.tv.channel.ChannelUpdateWork
import com.swordfish.lemuroid.app.tv.favorites.TVFavoritesFragment
import com.swordfish.lemuroid.app.tv.games.TVGamesFragment
import com.swordfish.lemuroid.app.tv.search.TVSearchFragment
import com.swordfish.lemuroid.app.tv.shared.BaseTVActivity
import com.swordfish.lemuroid.app.tv.shared.TVHelper
import com.swordfish.lemuroid.common.coroutines.launchOnState
import com.swordfish.lemuroid.common.coroutines.safeCollect
import com.swordfish.lemuroid.common.coroutines.safeLaunch
import com.swordfish.lemuroid.lib.injection.PerActivity
import com.swordfish.lemuroid.lib.injection.PerFragment
import com.swordfish.lemuroid.lib.library.covers.CustomCoverManager
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import dagger.Provides
import dagger.android.ContributesAndroidInjector
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import javax.inject.Inject

@OptIn(DelicateCoroutinesApi::class)
class MainTVActivity : BaseTVActivity(), BusyActivity {
    @Inject
    lateinit var gameLaunchTaskHandler: GameLaunchTaskHandler

    var mainViewModel: MainTVViewModel? = null

    override fun activity(): Activity = this

    override fun isBusy(): Boolean = mainViewModel?.inProgress?.value ?: false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.swordfish.lemuroid.app.tv.romm.PhoneUi.apply(this)
        setContentView(R.layout.activity_tv_main)

        val factory = MainTVViewModel.Factory(applicationContext)
        mainViewModel = ViewModelProvider(this, factory).get(MainTVViewModel::class.java)

        launchOnState(Lifecycle.State.CREATED) {
            mainViewModel?.inProgress?.safeCollect {
                findViewById<View>(R.id.tv_loading).isVisible = it
            }
        }

        val session = RommSession(this)
        if (savedInstanceState == null) {
            showSplash()
            if (session.isSignedIn) {
                // Pick up anything added to RomM since last time
                LibraryIndexScheduler.scheduleLibrarySync(applicationContext)
                // Upload any saves that couldn't reach RomM last time
                com.swordfish.lemuroid.app.tv.romm.RommSyncRetryWork.enqueueIfPending(applicationContext)
                // About every hour: contract requests, answers and results as notifications
                com.swordfish.lemuroid.app.tv.romm.ContractNotices.schedule(applicationContext)
            }
        }
        if (!session.isSignedIn) {
            startActivity(Intent(this, RommSignInActivity::class.java))
        }
        AppUpdater.checkInBackground(this, lifecycleScope)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (com.swordfish.lemuroid.app.tv.romm.Idle.consumeTouch(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        // Unlocks earned offline go to RetroAchievements whenever the app comes back to the front
        com.swordfish.lemuroid.app.tv.romm.OfflineAchievements.syncSoon(this)
        com.swordfish.lemuroid.app.tv.romm.Idle.touch()
    }

    private val selectHold = android.os.Handler(android.os.Looper.getMainLooper())
    private val openJohnny =
        Runnable {
            if (com.swordfish.lemuroid.app.tv.home.BigPictureFragment.menuMusicFocused && !isFinishing) {
                com.swordfish.lemuroid.app.tv.romm.JohnnyMusicSetup.show(this)
            }
        }

    /** A game controller's A button presses the selected item, the same as OK on the remote. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // A press while the screenshot slideshow is up just ends the slideshow
        if (com.swordfish.lemuroid.app.tv.romm.Idle.consumeKey(event)) return true
        // Nothing selected (after a finger scroll): the first controller press selects the current tab instead
        if (com.swordfish.lemuroid.app.tv.romm.FocusRescue.isNavigation(event) &&
            com.swordfish.lemuroid.app.tv.home.BigPictureFragment.onNothingSelected?.invoke() == true
        ) {
            return true
        }
        // Holding Select for 3 seconds on the Menu music tile opens the hidden Johnny Music set-up
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_SELECT) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                selectHold.removeCallbacks(openJohnny)
                selectHold.postDelayed(openJohnny, 3000)
            } else if (event.action == android.view.KeyEvent.ACTION_UP) {
                selectHold.removeCallbacks(openJohnny)
            }
        }
        // L and R bumpers switch between the tabs along the top
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_L1 || event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_R1) {
            val hook = com.swordfish.lemuroid.app.tv.home.BigPictureFragment.onBumper
            if (hook != null) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    hook(event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_R1)
                }
                return true
            }
        }
        com.swordfish.lemuroid.app.tv.romm.UiSounds.onKey(this, event)
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_A) {
            return super.dispatchKeyEvent(
                android.view.KeyEvent(event.downTime, event.eventTime, event.action, android.view.KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount),
            )
        }
        return super.dispatchKeyEvent(event)
    }

    /** The Larry Slop Software intro (with its chime), over the home screen while it loads, then a fade out. */
    private fun showSplash() {
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return
        val face = runCatching { BitmapFactory.decodeResource(resources, R.drawable.larry_head) }.getOrNull()
        // The music waits until the splash (and its chime) is done
        com.swordfish.lemuroid.app.tv.romm.MenuMusic.hold(((SplashView.LENGTH + 0.8f) * 1000).toLong())
        val splash = SplashView(this, face)
        root.addView(splash, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val shownAt = System.currentTimeMillis()
        val hide =
            object : Runnable {
                override fun run() {
                    // the whole animation plus a moment on the finished logo (never longer than 20 seconds)
                    val ready = splash.elapsed >= SplashView.LENGTH + 0.8f
                    if (!ready && System.currentTimeMillis() - shownAt < 20_000) {
                        splash.postDelayed(this, 100)
                        return
                    }
                    splash.fadeOut { runOnUiThread { root.removeView(splash) } }
                }
            }
        splash.postDelayed(hide, 300)
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        when (requestCode) {
            BaseGameActivity.REQUEST_PLAY_GAME -> {
                GlobalScope.safeLaunch {
                    gameLaunchTaskHandler.handleGameFinish(false, this@MainTVActivity, resultCode, data)
                    ChannelUpdateWork.enqueue(applicationContext)
                }
            }
        }
    }

    private fun ensureLegacyStoragePermissionsIfNeeded() {
        if (TVHelper.isSAFSupported(this) || hasLegacyPermissions()) {
            return
        }

        val requestPermission = ActivityResultContracts.RequestPermission()
        val requestPermissionLauncher =
            registerForActivityResult(requestPermission) { isGranted ->
                if (!isGranted) {
                    finish()
                }
            }
        requestPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasLegacyPermissions(): Boolean {
        val result = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
        return result == PackageManager.PERMISSION_GRANTED
    }

    @dagger.Module
    abstract class Module {
        @PerFragment
        @ContributesAndroidInjector(modules = [com.swordfish.lemuroid.app.tv.home.BigPictureFragment.Module::class])
        abstract fun bigPictureFragment(): com.swordfish.lemuroid.app.tv.home.BigPictureFragment

        @PerFragment
        @ContributesAndroidInjector(modules = [TVGamesFragment.Module::class])
        abstract fun tvGamesFragment(): TVGamesFragment

        @PerFragment
        @ContributesAndroidInjector(modules = [TVSearchFragment.Module::class])
        abstract fun tvSearchFragment(): TVSearchFragment

        @PerFragment
        @ContributesAndroidInjector(modules = [TVFavoritesFragment.Module::class])
        abstract fun tvFavoritesFragment(): TVFavoritesFragment

        @dagger.Module
        companion object {
            @Provides
            @PerActivity
            @JvmStatic
            fun gameInteractor(
                activity: MainTVActivity,
                retrogradeDb: RetrogradeDatabase,
                shortcutsGenerator: ShortcutsGenerator,
                gameLauncher: GameLauncher,
                customCoverManager: CustomCoverManager,
            ) = GameInteractor(activity, retrogradeDb, true, shortcutsGenerator, gameLauncher, customCoverManager)
        }
    }
}
