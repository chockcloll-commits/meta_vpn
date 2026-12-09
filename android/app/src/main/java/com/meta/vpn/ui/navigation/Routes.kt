package com.meta.vpn.ui.navigation

/**
 * NavHost routes for the Compose app. Screen builders own one route
 * each; the route names are frozen here so deep links, the FCM tap
 * handling and the bottom nav all agree.
 *
 * Bottom nav tabs: home, servers, messages, profile. Everything else
 * (tour, login, settings, colorPicker, splitTunnel, forcedUpdate,
 * maintenance, splash) is a full-screen destination with no bottom bar.
 */
object Routes {
    const val SPLASH = "splash"
    const val TOUR = "tour"
    const val LOGIN = "login"
    const val HOME = "home"
    const val SERVERS = "servers"
    const val SETTINGS = "settings"
    const val PROFILE = "profile"
    const val MESSAGES = "messages"
    const val COLOR_PICKER = "colorPicker"
    const val SPLIT_TUNNEL = "splitTunnel"
    const val FORCED_UPDATE = "forcedUpdate"
    const val MAINTENANCE = "maintenance"

    val BOTTOM_NAV = listOf(HOME, SERVERS, MESSAGES, PROFILE)
}
