package com.meta.vpn

import android.app.Application
import com.meta.vpn.di.AppContainer

/**
 * Application class for the Compose app. Holds the AppContainer (manual
 * DI — repository, tunnel bridge, FCM manager) so MainActivity and the
 * FirebaseMessagingService share one instance. Registered in the
 * manifest as android:name=".MetaApplication".
 */
class MetaApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
