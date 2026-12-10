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
class AppContainer(
    context: Context,
    repositoryOverride: ((MetaApiClient, PreferencesStore) -> MetaRepository)? = null,
) {

    private val appContext = context.applicationContext

    val preferencesStore: PreferencesStore by lazy { PreferencesStore(appContext) }

    val apiClient: MetaApiClient by lazy { MetaApiClient(preferencesStore) }

    /**
     * Test seam: a fake repository (scripted panel service) so the
     * session-restore regression test can drive the real launch path
     * without a live panel. The factory receives the container's own
     * [apiClient] / [preferencesStore] — the repository MUST share
     * them (the token lives on the api client), so the seam is a
     * factory, not a prebuilt instance. Production passes nothing.
     */
    val repository: MetaRepository by lazy {
        repositoryOverride?.invoke(apiClient, preferencesStore)
            ?: MetaRepository(apiClient, preferencesStore)
    }

    val tunnelBridge: TunnelBridge by lazy { TunnelBridge(appContext) }

    val fcmManager: FcmManager by lazy { FcmManager(repository, preferencesStore) }
}
