package lyrics.media

import android.service.notification.NotificationListenerService

/**
 * Declared so that media sessions can be read; does nothing itself.
 *
 * `MediaSessionManager.getActiveSessions` refuses to hand over other apps'
 * sessions unless the caller owns an enabled notification listener, and it
 * wants that listener's `ComponentName` passed in. Nothing is read from the
 * notifications themselves -- the grant is the key, not the contents.
 */
class MildNotificationListener : NotificationListenerService() {
    /**
     * Bound by the system for as long as access is granted, which makes it the
     * one part of the app that runs while the app is closed: the
     * lyrics overlays watch the players from here ([onConnected]).
     */
    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { onConnected?.invoke(this, android.content.ComponentName(this, MildNotificationListener::class.java)) }
    }

    companion object {
        /** Set by the app at start-up. */
        @Volatile var onConnected: ((android.content.Context, android.content.ComponentName) -> Unit)? = null
    }
}
