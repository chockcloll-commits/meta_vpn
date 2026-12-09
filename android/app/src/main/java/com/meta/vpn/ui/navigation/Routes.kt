package com.meta.vpn.ui.navigation

/**
 * NavHost routes for the Compose app. Screen builders own one route
 * each; the route names are frozen here so deep links, the FCM tap
 * handling and the bottom nav all agree.
 *
 * Bottom nav tabs: home, servers, settings, profile (SPEC §1.2 —
 * the web UI's four tabs; the messages inbox is a Settings sub-page,
 * not a tab). Everything else (tour, login, messages, splitTunnel,
 * forcedUpdate, maintenance, splash) is a full-screen destination
 * with no bottom bar; colorPicker is a bottom-sheet dialog over
 * Settings (SPEC §2.5.1), not a full screen.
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

    val BOTTOM_NAV = listOf(HOME, SERVERS, SETTINGS, PROFILE)
}
