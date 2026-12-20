package com.manhwareader

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.net.InetAddress

/** Another phone found over a direct connection. */
data class DirectDevice(val name: String, val address: String)

/**
 * Phone-to-phone connection with no router and no shared Wi-Fi (Wi-Fi Direct).
 * The receiving phone makes a small private network, the sending phone joins it.
 * All callbacks arrive on the main thread.
 */
@SuppressLint("MissingPermission")
class WifiDirect(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private val main = Handler(Looper.getMainLooper())

    companion object {
        /** Shared by every copy of the app, so a phone can join without anyone tapping an invitation. */
        private const val GROUP_NAME = "DIRECT-NX-NuxReader"
        private const val GROUP_PASS = "nuxreader-share"

        /** Joining by name needs Android 10 or newer. */
        fun canJoinAutomatically(): Boolean = Build.VERSION.SDK_INT >= 29

        /** The permission Android asks for before a phone may look for or join nearby Wi-Fi. */
        fun permissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

        fun hasPermission(context: Context): Boolean =
            permissions().all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }

        private fun why(reason: Int): String = when (reason) {
            WifiP2pManager.P2P_UNSUPPORTED -> "This phone doesn't support direct connection."
            WifiP2pManager.BUSY -> "Direct connection is busy. Turn Wi-Fi off and on, then try again."
            else -> "Couldn't start. Make sure Wi-Fi is on. On Android 12 or older, Location must be on too."
        }
    }

    fun wifiIsOn(): Boolean = runCatching {
        (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
    }.getOrDefault(true)

    private fun channelOrNull(): WifiP2pManager.Channel? {
        channel?.let { return it }
        val m = manager ?: return null
        val ch = runCatching { m.initialize(app, Looper.getMainLooper(), null) }.getOrNull()
        channel = ch
        return ch
    }

    private fun watch(actions: List<String>, onIntent: (Intent) -> Unit) {
        unwatch()
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = onIntent(i)
        }
        val filter = IntentFilter()
        actions.forEach { filter.addAction(it) }
        runCatching { ContextCompat.registerReceiver(app, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        receiver = r
    }

    private fun unwatch() {
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    private fun listener(onOk: () -> Unit, onFail: (Int) -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = onOk()
        override fun onFailure(reason: Int) = onFail(reason)
    }

    // ---------------------------------------------------------------- receiving phone

    /** Makes this phone the one others join. [fast] asks for the 5 GHz band (Android 10 and newer). */
    fun host(fast: Boolean, onName: (String) -> Unit, onReady: () -> Unit, onError: (String) -> Unit) {
        val m = manager
        val ch = channelOrNull()
        if (m == null || ch == null) {
            onError(why(WifiP2pManager.P2P_UNSUPPORTED))
            return
        }
        watch(listOf(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)) { i ->
            @Suppress("DEPRECATION")
            val d = i.getParcelableExtra<WifiP2pDevice>(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
            d?.deviceName?.takeIf { it.isNotBlank() }?.let(onName)
        }
        val plain = listener(onReady) { onError(why(it)) }
        // Clear any old group first, then start a fresh one.
        m.removeGroup(ch, listener({ create(m, ch, fast, plain, onReady, onError) }, { create(m, ch, fast, plain, onReady, onError) }))
    }

    private fun create(
        m: WifiP2pManager, ch: WifiP2pManager.Channel, fast: Boolean,
        plain: WifiP2pManager.ActionListener, onReady: () -> Unit, onError: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT >= 29) {
            // A group with a known name and password lets the sending phone join with no invitation to accept.
            val band = if (fast) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_AUTO
            val named = runCatching {
                WifiP2pConfig.Builder()
                    .setNetworkName(GROUP_NAME)
                    .setPassphrase(GROUP_PASS)
                    .setGroupOperatingBand(band)
                    .enablePersistentMode(false)
                    .build()
            }.getOrNull()
            if (named != null) {
                m.createGroup(ch, named, listener(onReady) {
                    // Some phones refuse a fixed name or the 5 GHz band: fall back to the phone's own choice.
                    m.createGroup(ch, plain)
                })
                return
            }
        }
        m.createGroup(ch, plain)
    }

    // ---------------------------------------------------------------- sending phone

    /** Looks for nearby phones. [onDevices] gets the full list each time it changes. */
    fun search(onDevices: (List<DirectDevice>) -> Unit, onError: (String) -> Unit) {
        val m = manager
        val ch = channelOrNull()
        if (m == null || ch == null) {
            onError(why(WifiP2pManager.P2P_UNSUPPORTED))
            return
        }
        watch(listOf(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)) {
            runCatching {
                m.requestPeers(ch) { list ->
                    onDevices(
                        list.deviceList.map {
                            DirectDevice(it.deviceName.orEmpty().ifBlank { "Phone" }, it.deviceAddress)
                        }
                    )
                }
            }
        }
        m.discoverPeers(ch, listener({}) { onError(why(it)) })
    }

    /** Joins [device]. [onConnected] gets the address of the other phone. */
    fun connect(device: DirectDevice, onConnected: (InetAddress) -> Unit, onError: (String) -> Unit) {
        val m = manager
        val ch = channelOrNull()
        if (m == null || ch == null) {
            onError(why(WifiP2pManager.P2P_UNSUPPORTED))
            return
        }
        val cfg = WifiP2pConfig()
        cfg.deviceAddress = device.address
        cfg.wps.setup = WpsInfo.PBC
        cfg.groupOwnerIntent = 0 // the receiving phone should be the host

        var finished = false
        watch(listOf(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)) {
            runCatching {
                m.requestConnectionInfo(ch) { info ->
                    if (!finished && info != null && info.groupFormed) {
                        val addr = info.groupOwnerAddress
                        if (info.isGroupOwner) {
                            finished = true
                            onError("Both phones tried to be the host. Turn direct connection off on the other phone, then on again, and retry.")
                        } else if (addr != null) {
                            finished = true
                            onConnected(addr)
                        }
                    }
                }
            }
        }
        runCatching { m.stopPeerDiscovery(ch, null) }
        m.connect(ch, cfg, listener({}) { onError(why(it)) })
    }

    /**
     * Joins a phone that started direct connection, by its network name and password.
     * No list and no invitation. Needs Android 10 or newer.
     */
    fun joinAutomatically(onConnected: (InetAddress) -> Unit, onError: (String) -> Unit) {
        val m = manager
        val ch = channelOrNull()
        if (m == null || ch == null || Build.VERSION.SDK_INT < 29) {
            onError(why(WifiP2pManager.P2P_UNSUPPORTED))
            return
        }
        val cfg = runCatching {
            WifiP2pConfig.Builder().setNetworkName(GROUP_NAME).setPassphrase(GROUP_PASS).build()
        }.getOrNull()
        if (cfg == null) {
            onError("This phone can't join automatically. Use Find phone directly.")
            return
        }
        var finished = false
        watch(listOf(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)) {
            runCatching {
                m.requestConnectionInfo(ch) { info ->
                    if (!finished && info != null && info.groupFormed) {
                        val addr = info.groupOwnerAddress
                        if (!info.isGroupOwner && addr != null) {
                            finished = true
                            onConnected(addr)
                        }
                    }
                }
            }
        }
        runCatching { m.stopPeerDiscovery(ch, null) }
        m.connect(ch, cfg, listener({}) { onError(why(it)) })
    }

    // ---------------------------------------------------------------- both

    fun stop() {
        unwatch()
        val m = manager
        val ch = channel
        channel = null
        if (m != null && ch != null) {
            runCatching { m.stopPeerDiscovery(ch, null) }
            runCatching { m.cancelConnect(ch, null) }
            runCatching { m.removeGroup(ch, null) }
            if (Build.VERSION.SDK_INT >= 27) {
                main.postDelayed({ runCatching { ch.close() } }, 1500)
            }
        }
    }
}
