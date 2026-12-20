package com.manhwareader

import android.app.Application
import android.os.Handler
import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.storage.StorageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Runs Send and Receive. The screens only show what is in here. */
class ShareViewModel(app: Application) : AndroidViewModel(app) {

    var recv by mutableStateOf<RecvStatus>(RecvStatus.Idle)
        private set
    /** A phone wants to send something and is waiting for Accept or Decline. */
    var incoming by mutableStateOf<Offer?>(null)
        private set
    var send by mutableStateOf<SendStatus>(SendStatus.Idle)
        private set
    val peers = mutableStateListOf<Peer>()

    private val main = Handler(Looper.getMainLooper())

    // ---- direct connection (no shared Wi-Fi) ----
    private var direct: WifiDirect? = null
    /** A line of status for the direct connection box, or null. */
    var directNote by mutableStateOf<String?>(null)
        private set
    /** Receiving phone: the direct network is up and others can join. */
    var directHosting by mutableStateOf(false)
        private set
    /** Receiving phone: the name the other phone will see in its list. */
    var directName by mutableStateOf<String?>(null)
        private set
    var directSearching by mutableStateOf(false)
        private set
    var directConnecting by mutableStateOf(false)
        private set
    val directDevices = mutableStateListOf<DirectDevice>()

    private fun wd(): WifiDirect {
        val d = direct ?: WifiDirect(getApplication<Application>())
        direct = d
        return d
    }

    fun directPermissionDenied() {
        directNote = "Direct connection needs that permission to find nearby phones. Allow it and try again."
    }

    /** Receiving phone: make a private network that the sending phone can join. */
    fun startDirectHost(fast: Boolean) {
        val d = wd()
        if (!d.wifiIsOn()) {
            directNote = "Turn Wi-Fi on first. You don't need to connect it to any network."
            return
        }
        directNote = "Starting…"
        d.host(
            fast = fast,
            onName = { directName = it },
            onReady = {
                directHosting = true
                directNote = null
            },
            onError = {
                directHosting = false
                directNote = it
            },
        )
    }

    /** Sending phone: look for phones that are hosting. */
    fun startDirectSearch() {
        val d = wd()
        if (!d.wifiIsOn()) {
            directNote = "Turn Wi-Fi on first. You don't need to connect it to any network."
            return
        }
        directDevices.clear()
        directSearching = true
        directNote = "Searching for nearby phones…"
        d.search(
            onDevices = { list ->
                directDevices.clear()
                directDevices.addAll(list)
                if (list.isNotEmpty()) directNote = "Tap the other phone:"
            },
            onError = {
                directSearching = false
                directNote = it
            },
        )
    }

    fun connectDirect(device: DirectDevice, chosen: List<Series>) {
        if (directConnecting) return
        directConnecting = true
        directNote = "Connecting to ${device.name}… On that phone, tap Accept on the connection invitation."
        val timeout = Runnable {
            if (directConnecting) {
                directConnecting = false
                directNote = "No answer. On the other phone, open Receive, start direct connection, and accept the invitation."
            }
        }
        main.postDelayed(timeout, 60_000)
        wd().connect(
            device = device,
            onConnected = { address ->
                main.removeCallbacks(timeout)
                directConnecting = false
                directNote = "Connected. Sending…"
                // Give the new network a moment to settle.
                main.postDelayed({ sendTo(Peer(device.name, address, Share.PORT), chosen) }, 1200)
            },
            onError = {
                main.removeCallbacks(timeout)
                directConnecting = false
                directNote = it
            },
        )
    }

    /** Sending phone: join the hosting phone by name, no list and no invitation to accept. */
    fun joinDirect(chosen: List<Series>) {
        if (directConnecting) return
        val d = wd()
        if (!d.wifiIsOn()) {
            directNote = "Turn Wi-Fi on first. You don't need to connect it to any network."
            return
        }
        directConnecting = true
        directNote = "Connecting… The other phone must have Start direct connection turned on."
        val timeout = Runnable {
            if (directConnecting) {
                directConnecting = false
                directNote = "Couldn't reach it. On the other phone, open Receive and tap Start direct connection, then try again. " +
                    "If it still fails, use Find phone directly."
            }
        }
        main.postDelayed(timeout, 45_000)
        d.joinAutomatically(
            onConnected = { address ->
                main.removeCallbacks(timeout)
                directConnecting = false
                directNote = "Connected. Sending…"
                main.postDelayed({ sendTo(Peer("the other phone", address, Share.PORT), chosen) }, 1200)
            },
            onError = {
                main.removeCallbacks(timeout)
                directConnecting = false
                directNote = it
            },
        )
    }

    fun stopDirect() {
        direct?.stop()
        direct = null
        directHosting = false
        directSearching = false
        directConnecting = false
        directName = null
        directNote = null
        directDevices.clear()
    }

    // ---- receiving ----
    private var serverJob: Job? = null
    private var server: ServerSocket? = null
    private var client: Socket? = null
    private var advertiser: PeerAdvertiser? = null
    private var decision: CompletableDeferred<Boolean>? = null
    private var waiting: RecvStatus.Waiting? = null

    // ---- sending ----
    private var sendJob: Job? = null
    private var finder: PeerFinder? = null
    private val holder = SocketHolder()
    @Volatile
    private var userCancelled = false

    // ================================================================ receive

    fun startReceiving() {
        if (serverJob?.isActive == true) return
        val app = getApplication<Application>()
        recv = RecvStatus.Idle
        serverJob = viewModelScope.launch(Dispatchers.IO) {
            val ss = try {
                ServerSocket(Share.PORT)
            } catch (e: IOException) {
                try {
                    ServerSocket(0)
                } catch (e2: IOException) {
                    recv = RecvStatus.Failed("Couldn't start receiving. Check that Wi-Fi is on.")
                    return@launch
                }
            }
            server = ss
            val name = Share.deviceName(app)
            val adv = PeerAdvertiser(app)
            adv.start(name, ss.localPort)
            advertiser = adv
            val ready = RecvStatus.Waiting(name, Share.localAddresses(), ss.localPort)
            waiting = ready
            recv = ready

            while (isActive) {
                val socket = try {
                    ss.accept()
                } catch (e: IOException) {
                    break
                }
                client = socket
                handle(socket, app)
                client = null
            }
        }
    }

    private suspend fun handle(socket: Socket, app: Application) {
        try {
            val result = Share.receiveSession(
                socket = socket,
                baseDir = Share.receivedDir(app),
                decide = { offer -> askUser(offer) },
                onProgress = { offer, got -> recv = RecvStatus.Receiving(offer.sender, got, offer.totalBytes) },
            )
            when (result) {
                is ReceiveResult.Done -> recv = RecvStatus.Finished(result.manhwa, result.files)
                is ReceiveResult.Declined -> if (recv !is RecvStatus.Failed) recv = waiting ?: RecvStatus.Idle
                is ReceiveResult.Rejected -> {}
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "connection lost"
            recv = RecvStatus.Failed(
                if (msg.contains("space", ignoreCase = true)) "This phone ran out of space. Free some space and try again."
                else "The transfer stopped: $msg"
            )
        } finally {
            runCatching { socket.close() }
            incoming = null
        }
    }

    /** Shown in the Accept box when the phone reports less free space than the transfer needs. */
    var spaceWarning by mutableStateOf<String?>(null)
        private set

    /** Free space as the phone reports it, counting space Android can clear by itself. */
    private fun freeSpace(dir: File): Long {
        var best = runCatching { dir.usableSpace }.getOrDefault(0L)
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching {
                val sm = getApplication<Application>().getSystemService(Context.STORAGE_SERVICE) as StorageManager
                best = maxOf(best, sm.getAllocatableBytes(sm.getUuidForPath(dir)))
            }
        }
        return best
    }

    private suspend fun askUser(offer: Offer): Boolean {
        val dir = Share.receivedDir(getApplication<Application>())
        dir.mkdirs()
        // Only a warning: some phones report free space wrongly, so you decide. A real shortage stops the transfer.
        val free = freeSpace(dir)
        spaceWarning = if (free < offer.totalBytes + 20L * 1024 * 1024) {
            "This phone says ${formatSize(free).ifEmpty { "0 KB" }} is free and the transfer is " +
                "${formatSize(offer.totalBytes).ifEmpty { "small" }}. It may not fit."
        } else null
        val d = CompletableDeferred<Boolean>()
        decision = d
        incoming = offer
        val accepted = withTimeoutOrNull(110_000L) { d.await() } ?: false
        incoming = null
        decision = null
        spaceWarning = null
        return accepted
    }

    /** The Accept / Decline buttons. */
    fun answer(accept: Boolean) {
        decision?.complete(accept)
    }

    fun stopReceiving() {
        stopDirect()
        decision?.complete(false)
        advertiser?.stop()
        advertiser = null
        runCatching { client?.close() }
        runCatching { server?.close() }
        client = null
        server = null
        serverJob?.cancel()
        serverJob = null
        incoming = null
        waiting = null
        recv = RecvStatus.Idle
    }

    // ================================================================== send

    /** Start looking for phones that are in Receive mode. */
    fun startLooking() {
        stopFinder()
        peers.clear()
        send = SendStatus.Looking
        val f = PeerFinder(
            getApplication<Application>(),
            onFound = { p ->
                main.post {
                    if (peers.none { it.address == p.address && it.port == p.port }) peers.add(p)
                }
            },
            onLost = { name -> main.post { peers.removeAll { it.name == name } } },
        )
        finder = f
        f.start()
    }

    private fun stopFinder() {
        finder?.stop()
        finder = null
    }

    fun sendTo(peer: Peer, chosen: List<Series>) {
        if (sendJob?.isActive == true) return
        stopFinder()
        sendJob = viewModelScope.launch(Dispatchers.IO) {
            transmit(peer.name, peer.address, peer.port, chosen)
        }
    }

    /** For when the phone doesn't show up on its own: "192.168.1.5" or "192.168.1.5:45454". */
    fun sendManual(text: String, chosen: List<Series>) {
        if (sendJob?.isActive == true) return
        stopFinder()
        sendJob = viewModelScope.launch(Dispatchers.IO) {
            val clean = text.trim()
            val host = clean.substringBefore(':').trim()
            val port = clean.substringAfter(':', "").trim().toIntOrNull() ?: Share.PORT
            val address = try {
                InetAddress.getByName(host)
            } catch (e: Exception) {
                send = SendStatus.Failed("That address doesn't look right.")
                return@launch
            }
            transmit(host, address, port, chosen)
        }
    }

    private fun transmit(name: String, address: InetAddress, port: Int, chosen: List<Series>) {
        val app = getApplication<Application>()
        userCancelled = false
        val items = ArrayList<SendItem>()
        var total = 0L
        for (s in chosen) {
            for (ch in s.chapters) {
                items.add(SendItem(Share.relPath(ch), ch.uri))
                total += ch.sizeBytes
            }
            // The cover goes along, so the other phone shows the same picture.
            s.coverImage?.let { items.add(SendItem(s.name + "/cover.jpg", it)) }
        }
        send = SendStatus.Connecting(name)
        try {
            val result = Share.transmit(
                context = app,
                address = address,
                port = port,
                senderName = Share.deviceName(app),
                manhwa = chosen.map { it.name },
                items = items,
                totalBytes = total,
                holder = holder,
                onWaiting = { send = SendStatus.WaitingAccept(name) },
                onProgress = { sent -> send = SendStatus.Sending(name, sent, total) },
            )
            send = if (result == SendResult.DONE) SendStatus.Done(name) else SendStatus.Declined(name)
        } catch (e: Exception) {
            if (!userCancelled) {
                send = SendStatus.Failed(
                    "Couldn't send. Make sure both phones are on the same Wi-Fi (or connected directly) and the other phone is on its Receive screen."
                )
            }
        }
    }

    fun cancelSend() {
        userCancelled = true
        runCatching { holder.socket?.close() }
        sendJob?.cancel()
        sendJob = null
        send = SendStatus.Idle
    }

    fun stopSending() {
        stopDirect()
        userCancelled = true
        stopFinder()
        runCatching { holder.socket?.close() }
        sendJob?.cancel()
        sendJob = null
        peers.clear()
        send = SendStatus.Idle
    }

    override fun onCleared() {
        stopReceiving()
        stopSending()
    }
}
