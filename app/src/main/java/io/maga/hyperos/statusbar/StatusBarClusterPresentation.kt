package io.maga.hyperos.statusbar

/** The four ROM hosts for three UI surfaces; don't double-mount the home start-side container. */
internal fun supportsClusterHost(host: String, containerId: String?): Boolean = when (host) {
    "MiuiPhoneStatusBarView", "ControlCenterStatusBarIcon" -> containerId == "system_icons"
    "MiuiKeyguardStatusBarView" -> containerId == "system_icons_container"
    "ControlCenterFakeStatusIcons" -> containerId == "system_icon_area"
    else -> false
}

/** A hidden OEM slot hides the cluster, not the replacement session. */
internal fun clusterOccupiesBatterySlot(nativeGone: Boolean, oemHidesSlot: Boolean, privacyOwnsSlot: Boolean) =
    !nativeGone && !oemHidesSlot && !privacyOwnsSlot

internal fun replacedClusterSlots(mergeWifi: Boolean): Set<String> = if (mergeWifi) MOBILE_AND_WIFI else MOBILE

private val MOBILE = setOf("mobile", "stacked_mobile")
private val MOBILE_AND_WIFI = MOBILE + "wifi"
