package io.maga.hyperos.statusbar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

/** One radio source for every surface; independent of OEM icon binding and visibility. */
internal class StatusBarClusterRadios(
    private val context: Context,
    private val changed: () -> Unit,
    private val warn: (String, Throwable) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val subscriptions = context.getSystemService(SubscriptionManager::class.java)
    private val phone = context.getSystemService(TelephonyManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val lines = LinkedHashMap<Int, Line>()
    private var running = false
    private var listening = false
    private var receiving = false
    private var activeListening = false
    private var knownSubscriptions: List<Int>? = null
    private val activeData = object : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
        override fun onActiveDataSubscriptionIdChanged(subId: Int) = safe("active data") { if (running) changed() }
    }
    private val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
        override fun onSubscriptionsChanged() = safe("subscriptions changed") { syncLines() }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = safe("radio event") {
            if (running) changed()
        }
    }

    private inner class Line(val manager: TelephonyManager) : TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener, TelephonyCallback.DisplayInfoListener {
        var registered = false
        var level = -1
        var label = ""
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = safe("signal") {
            if (running) { level = signalStrength.level; changed() }
        }
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) = safe("RAT") {
            if (running) { label = networkLabel(info.networkType, info.overrideNetworkType); changed() }
        }
    }

    fun start() {
        if (running) return
        running = true
        safe("subscribe") {
            subscriptions?.addOnSubscriptionsChangedListener(context.mainExecutor, listener)
            listening = subscriptions != null
        }
        safe("active data subscribe") {
            phone?.registerTelephonyCallback(context.mainExecutor, activeData)
            activeListening = phone != null
        }
        safe("radio receiver") {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.RSSI_CHANGED_ACTION)
            }
            context.registerReceiver(receiver, filter, null, main, Context.RECEIVER_EXPORTED)
            receiving = true
        }
        safe("initial subscriptions") { syncLines() }
    }

    fun stop() {
        running = false
        if (receiving) safe("unregister radio receiver") { context.unregisterReceiver(receiver) }
        if (listening) safe("unsubscribe") { subscriptions?.removeOnSubscriptionsChangedListener(listener) }
        if (activeListening) safe("active data unsubscribe") { phone?.unregisterTelephonyCallback(activeData) }
        receiving = false; listening = false; activeListening = false
        lines.values.forEach(::unregister)
        lines.clear()
        knownSubscriptions = null
    }

    private fun unregister(line: Line) {
        if (line.registered) safe("unregister SIM") { line.manager.unregisterTelephonyCallback(line) }
    }

    private fun syncLines() {
        if (!running) return
        val ids = subscriptions?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
            .map { it.subscriptionId }.distinct().take(2)
        if (subscriptions != null) knownSubscriptions = ids
        val old = LinkedHashMap(lines)
        lines.clear()
        for (id in ids) {
            val line = old.remove(id) ?: phone?.createForSubscriptionId(id)?.let { manager ->
                Line(manager).also { l ->
                    safe("initial SIM signal") { l.level = manager.signalStrength?.level ?: -1 }
                    safe("initial SIM RAT") { l.label = networkLabel(manager.dataNetworkType, 0) }
                    safe("register SIM") {
                        manager.registerTelephonyCallback(context.mainExecutor, l)
                        l.registered = true
                    }
                }
            }
            if (line != null) lines[id] = line
        }
        old.values.forEach(::unregister)
        changed()
    }

    fun snapshot(): StatusBarClusterState {
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val ids = knownSubscriptions.orEmpty()
        val active = SubscriptionManager.getActiveDataSubscriptionId()
        val data = active.takeIf { it in ids } ?: SubscriptionManager.getDefaultDataSubscriptionId().takeIf { it in ids }
            ?: ids.firstOrNull()
        fun level(index: Int) = ids.getOrNull(index)?.let { lines[it]?.level?.coerceAtLeast(0) ?: 0 } ?: -1
        return StatusBarClusterState(sim1 = level(0), sim2 = level(1), cell = lines[data]?.label.orEmpty(),
            wifi = wifiLevel(), airplane = airplane)
    }

    @Suppress("DEPRECATION")
    private fun wifiLevel(): Int = runCatching {
        val manager = wifi ?: return -1
        val info = manager.connectionInfo ?: return -1
        if (!manager.isWifiEnabled || info.networkId < 0) return -1
        if (info.rssi <= -127 /* WifiInfo.INVALID_RSSI is hidden */) return 0
        val max = manager.maxSignalLevel.coerceAtLeast(1)
        (manager.calculateSignalLevel(info.rssi) * 4 + max / 2) / max
    }.onFailure { warn("Wi-Fi state", it) }.getOrDefault(-1)

    private inline fun safe(step: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { warn(step, t) }
    }
}

/** Android display overrides take precedence over the underlying RAT (e.g. NSA over LTE). */
internal fun networkLabel(type: Int, override: Int): String = when (override) {
    TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G+"
    TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> "5G+"
    TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA -> "5G"
    TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA,
    TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4G+"
    else -> when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE, 19 /* LTE_CA */ -> if (type == 19) "4G+" else "4G"
        TelephonyManager.NETWORK_TYPE_HSPAP -> "H+"
        TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA -> "H"
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE -> "E"
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_GSM -> "G"
        TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_CDMA -> "1X"
        else -> ""
    }
}
