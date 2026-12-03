package io.github.ninetailsflip.lock

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import io.github.ninetailsflip.update.SetupChoices
import life.furrer.nine.core.KeyHelp
import life.furrer.nine.core.Nine
import life.furrer.nine.core.NineApp
import life.furrer.nine.core.NineSurface

/**
 * Lock's process: a persistent system app, started at boot (before the first unlock too). It
 * watches the keyguard and puts [LockActivity] over it whenever the phone locks, so the lock
 * screen is already there when the screen comes on.
 */
class LockApp : Application() {

    // Direct Boot: before the first unlock only device-protected storage is readable, so Lock
    // keeps everything (its look, the Nine prefs) there.
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base.createDeviceProtectedStorageContext())
    }

    override fun onCreate() {
        super.onCreate()
        Nine.init(
            NineApp(
                id = "lock",
                name = "Lock",
                tagline = "The lock screen",
                surfaces = listOf(
                    NineSurface(
                        id = "",
                        name = "Lock",
                        introText = "The lock screen: the time, notifications and music, and the PIN typed straight on the keypad.",
                        keyMap = listOf(
                            KeyHelp("Digits", "Type the PIN"),
                            KeyHelp("OK", "Unlock, or open the chosen notification"),
                            KeyHelp("Up / Down", "Choose a notification"),
                            KeyHelp("Left", "Dismiss a notification; on the music, the previous track"),
                            KeyHelp("Right", "On the music, the next track"),
                            KeyHelp("Back", "Delete a digit; with nothing typed, the screen off"),
                            KeyHelp("*", "Menu: flashlight, camera, emergency call"),
                        ),
                    ),
                ),
                websiteUrl = "https://github.com/NineTailsFlip",
                sourceUrl = "https://github.com/NineTailsFlip/lock9",
                trackerUrl = "https://github.com/NineTailsFlip/lock9/issues",
                settingsActivity = LookActivity::class.java,
            ),
        )
        runCatching { SetupChoices.adopt(this) }
        grantNotificationAccess()
        watchKeyguard()
        watchScreenOn()
    }

    private val handler = Handler(Looper.getMainLooper())

    /**
     * The screen came on to the keyguard with Lock not in front: something was started over it
     * while the screen was off (an app, a notification, adb), and the keyguard didn't change, so
     * nothing else brings Lock back - the stock lock screen would show. Lock puts itself in front
     * again, a moment after the screen comes on (by then it would have resumed if it were on top).
     * android_vendor_thor2's patch 0014 does the same from SystemUI, earlier; this covers a build
     * without it.
     */
    private fun watchScreenOn() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                handler.removeCallbacksAndMessages(SCREEN_ON_TOKEN)
                handler.postDelayed({ reassertIfCovered() }, SCREEN_ON_TOKEN, REASSERT_DELAY_MS)
            }
        }
        runCatching { registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON), RECEIVER_NOT_EXPORTED) }
            .onFailure { Log.w(TAG, "Can't hear the screen come on", it) }
    }

    private fun reassertIfCovered() {
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (locked && !LockActivity.topResumed) {
            Log.d(TAG, "screen on with the keyguard locked and Lock not in front: back in front")
            show(this, reassert = true)
        }
    }

    private fun watchKeyguard() {
        val km = getSystemService(KeyguardManager::class.java) ?: return
        try {
            km.addKeyguardLockedStateListener(mainExecutor) { locked -> onKeyguard(locked) }
        } catch (e: Exception) {
            Log.w(TAG, "Can't watch the keyguard: the stock lock screen stays", e)
            return
        }
        if (km.isKeyguardLocked) onKeyguard(true)
    }

    private fun onKeyguard(locked: Boolean) {
        Log.d(TAG, "keyguard ${if (locked) "locked" else "unlocked"}")
        if (locked) show(this) else LockActivity.current?.onUnlocked()
    }

    /** Lock reads the notifications to show them; a system app may grant itself the access. */
    private fun grantNotificationAccess() {
        val component = ComponentName(this, LockListener::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        val granted = runCatching {
            nm.javaClass.getMethod("setNotificationListenerAccessGranted", ComponentName::class.java, Boolean::class.javaPrimitiveType)
                .invoke(nm, component, true)
        }.isSuccess
        if (!granted) runCatching {
            val key = "enabled_notification_listeners"
            val now = Settings.Secure.getString(contentResolver, key).orEmpty().split(':').filter { it.isNotEmpty() }
            val flat = component.flattenToString()
            if (flat !in now) Settings.Secure.putString(contentResolver, key, (now + flat).joinToString(":"))
        }.onFailure { Log.w(TAG, "No notification access: the lock screen shows none", it) }
    }

    companion object {
        private const val TAG = "Lock"
        private val SCREEN_ON_TOKEN = Any()
        /** How long after the screen comes on Lock checks it's in front. */
        const val REASSERT_DELAY_MS = 500L

        /** [reassert]: Lock may already be there, a little late to resume; it keeps what's typed. */
        fun show(context: Context, reassert: Boolean = false) {
            try {
                context.startActivity(
                    Intent(context, LockActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        .putExtra(LockActivity.EXTRA_REASSERT, reassert),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't show the lock screen: the stock one stays", e)
            }
        }
    }
}
