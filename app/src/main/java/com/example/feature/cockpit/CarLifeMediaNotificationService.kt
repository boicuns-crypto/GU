package com.example.feature.cockpit

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.ClusterNavigationBridge

/**
 * [NotificationListenerService] granting [MediaPlayerController] access to
 * `MediaSessionManager.getActiveSessions(componentName)` across all installed music players
 * (Яндекс Музыка, Spotify, VK Музыка, Poweramp, YouTube Music и др.) and optionally feeding
 * brief navigator updates when [ClusterNavigationBridge] is explicitly enabled.
 */
class CarLifeMediaNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "CarLifeMediaNotificationService connected")
        MediaPlayerController.onNotificationListenerStateChanged(true)
    }

    override fun onListenerDisconnected() {
        Log.i(TAG, "CarLifeMediaNotificationService disconnected")
        MediaPlayerController.onNotificationListenerStateChanged(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!CarLifeUiLayoutPreferences.config.value.clusterNavigationOutputEnabled) return
        val pkg = sbn?.packageName ?: return
        if (!ClusterNavigationBridge.isSupportedNavigatorPackage(pkg)) return
        runCatching {
            val extras = sbn.notification?.extras ?: return@runCatching
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ClusterNavigationBridge.publishNavigatorSummaryIfEnabled(
                context = applicationContext,
                sourcePackage = pkg,
                title = title,
                text = text
            )
        }
    }

    companion object {
        private const val TAG = "CarLifeMediaNLS"
    }
}
