package com.meta.vpn.di

import android.content.Context
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.data.api.MetaApiClient
import com.meta.vpn.push.FcmManager
import com.meta.vpn.tunnel.TunnelBridge

/**
 * Manual DI container (no DI framework — the scaffold stays small and
 * explicit). Created once by MetaApplication; MainActivity and the
 * FirebaseMessagingService share it.
 *
 * Graph: PreferencesStore (DataStore) → MetaApiClient (Retrofit +
 * auth interceptor) → MetaRepository (panel API) → FcmManager.
 * TunnelBridge is independent (talks to MetaVpnService directly).
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val preferencesStore: PreferencesStore by lazy { PreferencesStore(appContext) }

    val apiClient: MetaApiClient by lazy { MetaApiClient(preferencesStore) }

    val repository: MetaRepository by lazy { MetaRepository(apiClient, preferencesStore) }

    val tunnelBridge: TunnelBridge by lazy { TunnelBridge(appContext) }

    val fcmManager: FcmManager by lazy { FcmManager(repository, preferencesStore) }
}
