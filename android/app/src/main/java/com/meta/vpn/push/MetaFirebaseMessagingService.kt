package com.meta.vpn.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.meta.vpn.MainActivity
import com.meta.vpn.MetaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * FirebaseMessagingService for the Compose app. Registered in the
 * manifest; the @capacitor/push-notifications MessagingService is
 * removed there (tools:node="remove") so exactly one service handles
 * MESSAGING_EVENT — that plugin's service forwarded tokens to a
 * Capacitor plugin that never initializes without a BridgeActivity.
 *
 * Behaviour mirrors the web UI's push listeners: a received push
 * refreshes the inbox (via FcmManager → AppViewModel) and a tapped
 * push also re-checks /splash. The notification itself is shown here
 * (the old plugin showed it); data-only messages refresh silently.
 * Delivery still depends on the panel's FCM service-account key
 * (fcm_service_account_json) — until that is configured, pushes are
 * never sent and the inbox polling is the delivery path.
 */
class MetaFirebaseMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun fcmManager() = (application as MetaApplication).container.fcmManager

    override fun onNewToken(token: String) {
        scope.launch { fcmManager().onTokenRefreshed(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val notification = message.notification
        if (notification != null) {
            showNotification(
                title = notification.title,
                body = notification.body,
                kind = message.data["kind"],
            )
        }
        scope.launch { fcmManager().onMessageReceived() }
    }

    private fun showNotification(title: String?, body: String?, kind: String?) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Meta VPN",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            manager.createNotificationChannel(channel)
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_PUSH_TAPPED, true)
            if (kind != null) putExtra(EXTRA_PUSH_KIND, kind)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val built = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title ?: "Meta VPN")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, built)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "meta-vpn-push"
        private const val NOTIFICATION_ID = 1001
        const val EXTRA_PUSH_TAPPED = "meta-vpn-push-tapped"
        const val EXTRA_PUSH_KIND = "meta-vpn-push-kind"
    }
}
