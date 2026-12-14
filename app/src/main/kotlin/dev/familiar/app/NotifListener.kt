package dev.familiar.app

import android.service.notification.NotificationListenerService

/** Lets the agent read notifications (codes, messages) without opening the shade. */
class NotifListener : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        Hub.start(applicationContext)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    companion object {
        @Volatile
        var instance: NotifListener? = null
    }
}
