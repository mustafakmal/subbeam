package tv.subtitleoverlay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

/** Allows MediaSessionManager access after the user enables SubBeam in Android settings. */
class PlaybackSessionNotificationListener : NotificationListenerService() {
    companion object {
        fun hasAccess(context: Context): Boolean {
            val expected = ComponentName(context, PlaybackSessionNotificationListener::class.java)
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                .orEmpty().split(':').any { raw -> ComponentName.unflattenFromString(raw) == expected }
        }
    }
}
