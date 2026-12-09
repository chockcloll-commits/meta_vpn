package com.meta.vpn.push

import com.google.firebase.messaging.FirebaseMessaging
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await

/**
 * FCM push, direct Firebase Messaging (no Capacitor bridge in the new
 * UI — see the manifest note). Decision (scaffold 2026-12-09):
 * Firebase Messaging directly (com.google.firebase:firebase-messaging
 * via firebase-bom 33.7.0, google-services.json already in the repo for
 * project meta-9387a), because the Capacitor PushNotifications plugin
 * needs a BridgeActivity to receive tokens and the Compose app has
 * none. Token registration is the same as the web UI: one POST per
 * token to POST /api/v2/fcm-token { token, device_info }, and
 * re-registering the same token is a no-op. The panel's server side
 * is still the open item (fcm_service_account_json was empty — push
 * attempts return fcm_not_configured); inbox polling remains the
 * delivery path until that is configured, exactly as before.
 *
 * Events flow to AppViewModel, which refreshes the inbox and re-checks
 * the forced-update / splash state — the same reactions the web UI's
 * push listeners had (a received push refreshes the inbox so a pushed
 * dialog or banner appears without reopening the app; a tapped push
 * re-checks /splash).
 */
class FcmManager(
    private val repository: MetaRepository,
    private val prefs: PreferencesStore,
) {
    sealed interface FcmEvent {
        /** A push arrived while the app is in the foreground. */
        data object MessageReceived : FcmEvent

        /** The user tapped a push notification. */
        data object MessageTapped : FcmEvent

        /** FCM issued a (possibly new) token. */
        data class TokenRefreshed(val token: String) : FcmEvent
    }

    private val _events = MutableSharedFlow<FcmEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<FcmEvent> = _events.asSharedFlow()

    /**
     * Requests the FCM token and posts it to the panel when it changed.
     * Best-effort: any failure leaves the stored token alone and the
     * inbox polling still delivers. Call after login / session restore
     * (the web UI only registered when logged in).
     */
    suspend fun registerTokenIfNeeded(): Boolean {
        return try {
            val token = FirebaseMessaging.getInstance().token.await()
            if (token.isBlank()) return false
            val stored = prefs.getFcmToken()
            if (stored == token) return true
            repository.postFcmToken(token)
            prefs.setFcmToken(token)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Called by MetaFirebaseMessagingService when FCM rotates the token. */
    suspend fun onTokenRefreshed(token: String) {
        try {
            repository.postFcmToken(token)
            prefs.setFcmToken(token)
        } catch (_: Exception) {
            // Best effort — the next registerTokenIfNeeded() retries.
        }
        _events.emit(FcmEvent.TokenRefreshed(token))
    }

    /** Called by MetaFirebaseMessagingService on a received message. */
    suspend fun onMessageReceived() {
        _events.emit(FcmEvent.MessageReceived)
    }

    /** Called when the user taps a push notification. */
    suspend fun onMessageTapped() {
        _events.emit(FcmEvent.MessageTapped)
    }
}
