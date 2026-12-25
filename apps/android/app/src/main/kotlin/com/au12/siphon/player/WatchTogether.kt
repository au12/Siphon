package com.au12.siphon.player

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.au12.siphon.AppLog
import com.au12.siphon.core.Together
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Watch Together on Android: hosting (a TCP server advertised over NSD, the same `_siphon-wt._tcp` service the Apple
 * apps use) and joining, and keeping the player in step. Each person plays their own copy; only positions and
 * play/pause go over the network. One instance is the app's; the demo makes a second one as a guest.
 */
class WatchTogetherSession(private val deviceName: String, private val opensPlayer: Boolean = true) {
    /** Opens what the host plays (set by the app). */
    var onHostItem: ((HostItem) -> Unit)? = null

    sealed class Role { object Off : Role(); object Hosting : Role(); data class Joined(val host: String) : Role() }
    data class HostItem(val serverId: String, val ratingKey: String, val title: String)
    data class Peer(val name: String, val host: InetAddress, val port: Int)

    var role by mutableStateOf<Role>(Role.Off); private set
    val people = mutableStateListOf<String>()
    val nearby = mutableStateListOf<Peer>()
    var status by mutableStateOf<String?>(null); private set
    var hostItem by mutableStateOf<HostItem?>(null); private set
    var received = 0; private set

    /** The player being kept in step. */
    var player: PlayerModel? = null; private set
    /** The player that opened last, whether or not Watch Together is on (the demo hosts from it). */
    var lastOpened: PlayerModel? = null; private set

    val isActive get() = role != Role.Off

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null
    private class Guest(val socket: Socket, val out: OutputStream) { @Volatile var name = "Someone" }
    private val guests = CopyOnWriteArrayList<Guest>()
    private var hostSocket: Socket? = null
    private var hostOut: OutputStream? = null
    private var title = ""
    private var serverId = ""
    private var ratingKey = ""
    private var lastState: Triple<Boolean, Double, Long>? = null
    private var halfTrip = 0.05
    private val pingSent = HashMap<Int, Long>()
    private var pingId = 0
    private var applyingRemote = false
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    private val heartbeat = object : Runnable {
        override fun run() {
            when (role) {
                Role.Hosting -> broadcastState()
                is Role.Joined -> { pingId += 1; pingSent.keys.removeAll { it < pingId - 5 }; pingSent[pingId] = System.nanoTime(); sendHost(Together.Message("ping", id = pingId)) }
                Role.Off -> return
            }
            main.postDelayed(this, 3000)
        }
    }

    /** Called when a player opens: a host tells guests about a new title, a guest catches up with the host. */
    fun attach(model: PlayerModel) {
        lastOpened = model
        if (role == Role.Off || player === model) return
        player = model
        when (role) {
            Role.Hosting -> if (model.item.ratingKey != ratingKey || model.item.serverId != serverId) {
                title = displayTitle(model.item); serverId = model.item.serverId; ratingKey = model.item.ratingKey
                val m = hello(); guests.forEach { send(it.out, m) }
            }
            is Role.Joined -> lastState?.let { (playing, pos, at) ->
                follow(playing, if (playing) pos + (System.nanoTime() - at) / 1e9 else pos)
            }
            Role.Off -> {}
        }
    }

    fun detach(model: PlayerModel) {
        if (player === model) player = null
        if (lastOpened === model) lastOpened = null
    }

    private fun displayTitle(item: PlaybackItem) =
        if (item.showTitle != null) listOfNotNull(item.showTitle, item.episodeLabel).joinToString(" · ") else item.title

    private fun hello() = Together.Message("hello", name = deviceName, title = title, serverId = serverId, ratingKey = ratingKey,
        playing = player?.paused?.not() ?: false, pos = player?.now)

    // Hosting

    fun startHosting(context: Context, model: PlayerModel) {
        stop()
        player = model
        title = displayTitle(model.item); serverId = model.item.serverId; ratingKey = model.item.ratingKey
        val socket = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(Together.PORT)) } }
            .recoverCatching { ServerSocket(0) }
            .getOrElse { status = "Couldn't host: ${it.message}"; return }
        server = socket
        role = Role.Hosting
        status = "Others on this network can join from Watch Together."
        io.execute { acceptLoop(socket) }
        advertise(context, socket.localPort)
        main.postDelayed(heartbeat, 3000)
        AppLog.info("Watch Together: hosting $title")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val s = runCatching { socket.accept() }.getOrNull() ?: break
            s.tcpNoDelay = true
            val g = Guest(s, s.getOutputStream())
            guests.add(g)
            main.post { send(g.out, hello()) }
            io.execute { readLoop(s) { m -> hostReceived(m, g) }; main.post { dropGuest(g) } }
        }
    }

    private fun hostReceived(m: Together.Message, g: Guest) {
        when (m.t) {
            "hello" -> { g.name = m.name ?: "Someone"; refreshPeople(); AppLog.info("Watch Together: ${g.name} joined") }
            "cmd" -> {
                val p = player ?: return
                applyingRemote = true
                when (m.op) {
                    "play" -> p.play()
                    "pause" -> p.pause()
                    "seek" -> m.pos?.let { p.seek(it) }
                }
                applyingRemote = false
                broadcastState()
            }
            "ping" -> send(g.out, Together.Message("pong", id = m.id))
            "bye" -> dropGuest(g)
        }
    }

    private fun refreshPeople() { people.clear(); people.addAll(guests.map { it.name }) }

    private fun dropGuest(g: Guest) {
        if (!guests.remove(g)) return
        runCatching { g.socket.close() }
        refreshPeople()
        AppLog.info("Watch Together: ${g.name} left")
    }

    fun broadcastState() {
        val p = player ?: return
        if (role != Role.Hosting) return
        val m = Together.Message.state(!p.paused, p.now)
        guests.forEach { send(it.out, m) }
    }

    private fun advertise(context: Context, port: Int) {
        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsd = manager
        val info = NsdServiceInfo().apply { serviceName = "$deviceName · $title".take(60); serviceType = Together.SERVICE_TYPE; this.port = port }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { AppLog.error("Watch Together: couldn't advertise ($code)") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    // Joining

    fun browse(context: Context) {
        stopBrowsing()
        nearby.clear()
        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsd = manager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) { main.post { nearby.removeAll { it.name == info.serviceName } } }
            @Suppress("DEPRECATION")
            override fun onServiceFound(info: NsdServiceInfo) {
                if (registration != null && role == Role.Hosting) return
                runCatching {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, code: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host ?: return
                            main.post {
                                nearby.removeAll { it.name == info.serviceName }
                                nearby.add(Peer(info.serviceName, host, info.port))
                            }
                        }
                    })
                }
            }
        }
        discovery = listener
        runCatching { manager.discoverServices(Together.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun stopBrowsing() {
        discovery?.let { d -> runCatching { nsd?.stopServiceDiscovery(d) } }
        discovery = null
    }

    fun join(peer: Peer) = connect(peer.name) { Socket().apply { connect(InetSocketAddress(peer.host, peer.port), 5000) } }

    /** "address" or "address:port", for a tailnet where NSD doesn't reach. */
    fun join(address: String) {
        val parts = address.trim().split(":", limit = 2)
        val host = parts.firstOrNull()?.takeIf { it.isNotEmpty() } ?: run { status = "Type the host's address."; return }
        val port = parts.getOrNull(1)?.toIntOrNull() ?: Together.PORT
        connect(host) { Socket().apply { connect(InetSocketAddress(host, port), 5000) } }
    }

    private fun connect(name: String, open: () -> Socket) {
        stop()
        status = "Joining $name…"
        io.execute {
            val s = runCatching(open).getOrElse { e -> main.post { status = "Couldn't join $name: ${e.message}" }; return@execute }
            s.tcpNoDelay = true
            main.post {
                hostSocket = s
                hostOut = s.getOutputStream()
                sendHost(Together.Message("hello", name = deviceName))
                main.postDelayed(heartbeat, 3000)
            }
            readLoop(s) { m -> guestReceived(m) }
            main.post { if (hostSocket === s && role != Role.Off) { status = "Lost the session."; stop(keepStatus = true) } }
        }
    }

    private fun guestReceived(m: Together.Message) {
        received += 1
        when (m.t) {
            "hello" -> {
                val host = m.name ?: "host"
                role = Role.Joined(host)
                people.clear(); people.add(host)
                if (m.serverId != null && m.ratingKey != null) {
                    val item = HostItem(m.serverId!!, m.ratingKey!!, m.title ?: "")
                    if (item != hostItem) { hostItem = item; if (opensPlayer) onHostItem?.invoke(item) }
                }
                status = "Watching with $host"
                AppLog.info("Watch Together: joined $host for ${m.title ?: "?"}")
                if (m.playing != null && m.pos != null) { lastState = Triple(m.playing!!, m.pos!!, System.nanoTime()); follow(m.playing!!, m.pos!!) }
            }
            "state" -> if (m.playing != null && m.pos != null) { lastState = Triple(m.playing!!, m.pos!!, System.nanoTime()); follow(m.playing!!, m.pos!!) }
            "pong" -> m.id?.let { pingSent.remove(it) }?.let { halfTrip = minOf(1.0, (System.nanoTime() - it) / 2e9) }
            "bye" -> { status = "The host ended Watch Together."; stop(keepStatus = true) }
        }
    }

    private fun follow(playing: Boolean, pos: Double) {
        val p = player ?: return
        // A seek on its way counts as done, and a stream still filling its buffer is left to it: correcting either would
        // only start it over. A seek in a conversion starts a new one on the server, so that takes a bigger gap.
        if (p.isSettling || p.buffering) {
            if (playing == p.paused) { applyingRemote = true; if (playing) p.play() else p.pause(); applyingRemote = false }
            return
        }
        val action = Together.adjust(p.now, !p.paused, pos, playing, halfTrip, tolerance = if (p.isTranscode) 6.0 else 1.0)
        applyingRemote = true
        when (action) {
            Together.Action.None -> {}
            Together.Action.Play -> p.play()
            Together.Action.Pause -> p.pause()
            is Together.Action.Seek -> { p.seek(action.to); if (action.play) p.play() else p.pause() }
        }
        applyingRemote = false
    }

    /** Called by the player after the person plays, pauses or seeks. */
    fun localChange(op: String, pos: Double? = null) {
        if (applyingRemote) return
        when (role) {
            Role.Hosting -> broadcastState()
            is Role.Joined -> sendHost(Together.Message.cmd(op, pos))
            Role.Off -> {}
        }
    }

    /** A guest asks the host to play, pause or seek (the demo uses this without a player). */
    fun command(op: String, pos: Double? = null) = sendHost(Together.Message.cmd(op, pos))

    // Plumbing

    private fun sendHost(m: Together.Message) { hostOut?.let { send(it, m) } }

    private fun send(out: OutputStream, m: Together.Message) {
        val bytes = Together.encode(m).toByteArray()
        io.execute { runCatching { synchronized(out) { out.write(bytes); out.flush() } } }
    }

    private fun readLoop(s: Socket, handle: (Together.Message) -> Unit) {
        runCatching {
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                val m = Together.decode(line) ?: continue
                main.post { handle(m) }
            }
        }
    }

    fun stop(keepStatus: Boolean = false) {
        main.removeCallbacks(heartbeat)
        val bye = Together.Message("bye")
        guests.forEach { g -> send(g.out, bye); io.execute { Thread.sleep(100); runCatching { g.socket.close() } } }
        guests.clear()
        hostOut?.let { send(it, bye) }
        hostSocket?.let { s -> io.execute { Thread.sleep(100); runCatching { s.close() } } }
        hostSocket = null; hostOut = null
        server?.let { runCatching { it.close() } }
        server = null
        registration?.let { r -> runCatching { nsd?.unregisterService(r) } }
        registration = null
        if (role != Role.Off) AppLog.info("Watch Together: ended")
        role = Role.Off
        people.clear()
        hostItem = null
        lastState = null
        pingSent.clear()
        player = null
        if (!keepStatus) status = null
    }

    companion object {
        fun deviceName(context: Context): String =
            runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
                ?: Build.MODEL ?: "Android"
    }
}

/** The app's Watch Together session. */
object WatchTogether {
    private var session: WatchTogetherSession? = null
    fun get(context: Context): WatchTogetherSession =
        session ?: WatchTogetherSession(WatchTogetherSession.deviceName(context)).also { s ->
            val app = context.applicationContext
            s.onHostItem = { item -> PlayerActivity.openForTogether(app, item) }
            session = s
        }
    val player: PlayerModel? get() = session?.player
    fun localChange(op: String, pos: Double?) = session?.localChange(op, pos)
}
