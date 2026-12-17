package dev.toli.crew.link

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.Friend
import dev.toli.core.link.LinkBench
import dev.toli.core.link.LinkEngine
import dev.toli.core.link.Member
import dev.toli.core.link.PairTicket
import dev.toli.core.link.PathKind
import dev.toli.core.link.newToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** One line for the user, and the group for the details view. */
data class LinkStatus(val line: String = "Not in a crew", val direct: DirectState? = null, val vpn: Boolean = false)

class LinkFailed(message: String) : Exception(message)

internal data class Speed(val echoUs: Long, val mbps: Double) {
    fun beats(other: Speed) = echoUs < other.echoUs && mbps > other.mbps
}

/**
 * Finds the crew's phones and keeps sockets to them open over every path that works. The engine decides which path carries data.
 *
 * Who does what: the anchor raises the Wi-Fi Direct group and everybody else dials it, also over the LAN. Between two
 * phones that are not the anchor, the one with the smaller node id dials. When the anchor is gone, the crew regroups
 * under the next phone in roster order, which every phone already knows.
 */
class Connector(context: Context, private val link: LinkEngine, private val store: LinkStore) {
    private val self = link.identity.node
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val direct = WifiDirectPath(context)
    private val lan = LanPath(context)
    private val finder = LanFinder(context, lan)
    private val bench = LinkBench(link)

    private val _status = MutableStateFlow(LinkStatus())
    val status: StateFlow<LinkStatus> = _status.asStateFlow()
    private val _invite = MutableStateFlow<Invite?>(null)
    /** The invitation to show as a QR code while pairing is open. It changes after each phone that used it. */
    val invite: StateFlow<Invite?> = _invite.asStateFlow()

    /** Serialises host, join, resume and leave. */
    private val turn = Mutex()
    private var door: ServerSocket? = null
    private var jobs: Job? = null
    @Volatile private var crew: SavedCrew? = null
    /** Sockets this phone dialled. The engine closes a socket when its path is dead. */
    private val dialled = ConcurrentHashMap<Pair<NodeId, PathKind>, Socket>()
    private val found = ConcurrentHashMap<Hash, Pair<String, Int>>()
    @Volatile private var group: DirectState? = null

    /** Raises this phone's group and opens pairing. Safe to call again to open pairing for the next phone. */
    suspend fun host(): Invite = turn.withLock {
        val c = crew
        if (c != null && c.anchor != self) {
            throw LinkFailed("Add phones from ${c.members.firstOrNull { it.node == c.anchor }?.name ?: "the other phone"}. It holds this crew together.")
        }
        if (c == null) store.all().forEach { store.remove(it.node) } // A new crew: phones of an earlier one need a new code.
        say("Starting the link")
        open()
        val raised = try { raise() } catch (e: DirectFailed) {
            if (lan.addresses().isEmpty()) {
                if (c == null) shut()
                throw LinkFailed("Turn on Wi-Fi to add a phone. ${e.message}")
            }
            null // phones on the same Wi-Fi can still join
        }
        group = raised
        save(SavedCrew(self, c?.members ?: listOf(me()), raised?.frequency ?: 0))
        if (jobs == null) jobs = keep()
        fresh()
    }

    /** Stops offering invitations. Phones that are in the crew stay. */
    @Synchronized fun closePairing() {
        _invite.value = null
        link.offer(null)
    }

    /**
     * Joins the crew behind [payload], the text of a QR code or link. [onCode] gets the host's name and the four digits
     * that both screens show. Returns when the host's owner has agreed and a first path is up; further paths follow.
     */
    suspend fun join(payload: String, onCode: (host: String, code: String) -> Unit): NodeId = turn.withLock {
        val invite = Invite.parse(payload) ?: throw LinkFailed("This is not a Toli invitation.")
        val ticket = invite.ticket
        if (ticket.cert == link.identity.certHash) throw LinkFailed("This is this phone's own invitation.")
        if (door != null) { goodbye(); shut() }
        say("Joining ${ticket.name}")
        open()
        val host = Member(ticket.cert.take(16), ticket.name, ticket.cert, ticket.addrs, ticket.port, ticket.direct)
        onCode(ticket.name, link.pairCode(ticket))
        try {
            firstPath(host, invite)
        } catch (e: Exception) {
            shut()
            say("Could not join ${ticket.name}")
            throw e
        }
        store.all().forEach { if (it.certHash != ticket.cert) store.remove(it.node) } // Phones of an earlier crew need a new code.
        save(SavedCrew(host.node, listOf(host, me()), invite.frequency))
        jobs = keep()
        host.node
    }

    /** Dials LAN and Wi-Fi Direct at the same time and returns when the first is up. The engine lets one phone use the ticket on both. */
    private suspend fun firstPath(host: Member, invite: Invite) {
        val up = CompletableDeferred<Unit>()
        val errors = ArrayList<Throwable>()
        suspend fun attempt(kind: PathKind, dial: suspend () -> Socket?) {
            try {
                attach(host, kind, dial() ?: throw LinkFailed("${host.name} does not answer"), invite.ticket)
                up.complete(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(errors) { errors += e }
            }
        }
        val tries = scope.launch {
            launch { attempt(PathKind.LAN) { lan.dial(host.addrs, host.port) } }
            host.direct?.let { g ->
                launch { attempt(PathKind.WIFI_DIRECT) { dialOwner(direct.join(g, invite.frequency.takeIf { it > 0 }), host) } }
            }
        }
        tries.invokeOnCompletion {
            val why = synchronized(errors) { errors.map { it.message ?: it.javaClass.simpleName }.distinct().joinToString(". ") }
            up.completeExceptionally(LinkFailed("Could not join ${host.name}. $why"))
        }
        try {
            up.await()
        } catch (e: Throwable) {
            tries.cancelAndJoin()
            throw e
        }
    }

    /**
     * Follows the roster: whom to reach, how to trust them, and which group this phone raises if it must. Call it on every
     * phone, the Lead included, with each roster the crew engine accepted. This class does not read the inbox itself,
     * because the engine hands waiting messages to the first reader.
     */
    fun use(roster: CrewMsg.Roster) {
        val c = crew ?: return
        val members = roster.members.take(MAX_CREW).mapNotNull { it.checked() }
        if (members.none { it.node == self }) return
        members.forEach { m ->
            if (m.node == self) { if (c.anchor != self) m.direct?.let { store.setGroup(self, it) } }
            else if (store.all().none { it.node == m.node && it.certHash == m.certHash }) store.put(Friend(m.node, m.name, m.certHash))
        }
        edit { now ->
            val anchor = listOf(now.anchor, roster.lead).firstOrNull { a -> members.any { it.node == a } } ?: self
            now.copy(anchor = anchor, members = members.map { if (it.node == self) me() else it })
        }
    }

    /** This phone and everyone in its crew, for the Lead's roster. The Lead names the group each phone would raise. */
    fun members(): List<Member> = crew?.members.orEmpty().map { m ->
        if (m.node == self) me() else m.copy(direct = m.direct ?: store.group(m.node), addrs = found[m.certHash]?.let { listOf(it.first) } ?: m.addrs)
    }

    /** Goes back to the last crew after the app was restarted. False when there is none or it is too old. */
    suspend fun resume(maxAgeMs: Long = 15 * 60_000): Boolean = turn.withLock {
        if (door != null) return true
        val c = store.crew?.takeIf { System.currentTimeMillis() - it.at in 0..maxAgeMs } ?: return false
        open()
        crew = c
        jobs = keep()
        true
    }

    /** Leaves the crew and forgets every paired phone, also those only the roster named. Coming back takes a new code. */
    suspend fun leave() = turn.withLock {
        goodbye()
        store.all().forEach { store.remove(it.node) }
        store.crew = null
        shut()
        say("Not in a crew")
    }

    // ---- inside ----

    private fun goodbye() { crew?.members?.forEach { if (it.node != self) link.close(it.node, "left") } }
    private fun say(line: String) { _status.value = _status.value.copy(line = line) }
    private fun me() = Member(self, link.identity.name, link.identity.certHash, lan.addresses(), door?.localPort ?: PORT, store.group(self))
    @Synchronized private fun save(c: SavedCrew) { c.copy(at = System.currentTimeMillis()).let { crew = it; store.crew = it } }

    /** Several loops change the crew, so each change starts from the current one. */
    @Synchronized private fun edit(change: (SavedCrew) -> SavedCrew) {
        val c = crew ?: return
        change(c).let { if (it != c) save(it) }
    }

    /** The same port after each restart when it is free, so that saved addresses keep working. */
    private fun open() {
        if (door != null) return
        val d = try { listen(PORT) } catch (_: IOException) { listen(0) }
        door = d
        link.accept(d, PathKind.LAN) // the dialling phone tells the engine the real kind
        finder.start(link.identity.certHash, d.localPort, { store.all().map { it.certHash } }) { cert, addr, port -> found[cert] = addr to port }
    }

    private fun listen(port: Int) = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) }

    private suspend fun raise() = direct.host(store.group(self), radiosFor(lan.routerFrequency, store.fiveBeside24 == true))

    private suspend fun shut() {
        jobs?.cancelAndJoin(); jobs = null
        closePairing()
        crew = null
        finder.stop()
        door?.close(); door = null
        dialled.values.forEach { runCatching { it.close() } }; dialled.clear()
        found.clear()
        direct.leave()
        group = null
    }

    /** Opens pairing with a new token, for the first phone and after each phone that used one. */
    @Synchronized private fun fresh(token: String = newToken()): Invite {
        val raised = group?.takeIf { it.isOwner }
        val ticket = PairTicket(
            name = link.identity.name, cert = link.identity.certHash, token = token, port = door!!.localPort,
            addrs = lan.addresses(), direct = raised?.let { store.group(self) },
        )
        link.offer(ticket)
        return Invite(ticket, raised?.frequency ?: 0).also { _invite.value = it }
    }

    /** The way in has changed. The token stays, so that a code somebody is scanning right now still works. */
    @Synchronized private fun refresh() { _invite.value?.let { fresh(it.ticket.token) } }

    private suspend fun attach(peer: Member, kind: PathKind, socket: Socket, ticket: PairTicket?) {
        try {
            link.connected(socket, kind, peer.certHash, ticket)
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
        dialled[peer.node to kind] = socket
    }

    private fun alive(node: NodeId, kind: PathKind) = dialled[node to kind]?.isClosed == false

    private suspend fun dialOwner(group: DirectState, owner: Member): Socket? =
        LanPath.connect(group.ownerAddress!!.hostAddress!!, owner.port, DIAL_MS, null)

    private fun keep() = scope.launch {
        // A request has burnt its ticket, so the next phone needs a new one.
        launch { link.pairRequests.collect { if (_invite.value != null) fresh() } }
        launch { watchJoins() }
        launch { keepLan() }
        launch { keepDirect() }
        while (true) { describe(); delay(TICK_MS) }
    }

    /** A phone that came in becomes part of the crew, and the crew file stays young while somebody is here. */
    private suspend fun watchJoins() {
        var savedAt = 0L
        while (true) {
            val c = crew ?: return
            val here = link.peers.value.values.filter { it.up }
            val new = here.filter { p -> c.members.none { it.node == p.node } }
                .mapNotNull { p -> store.all().firstOrNull { it.node == p.node }?.let { Member(it.node, p.name, it.certHash, port = PORT, direct = store.group(it.node)) } }
            val now = SystemClock.elapsedRealtime()
            if (new.isNotEmpty()) edit { it.copy(members = it.members + new) }
            else if (here.isNotEmpty() && now - savedAt > SAVE_EVERY_MS) { edit { it.copy(at = System.currentTimeMillis()) }; savedAt = now }
            delay(TICK_MS)
        }
    }

    private suspend fun keepLan() {
        val nextTry = HashMap<NodeId, Long>(); val wait = HashMap<NodeId, Long>()
        var mine = emptyList<String>(); var seen = emptyMap<Hash, Pair<String, Int>>()
        while (true) {
            val c = crew ?: return
            val here = lan.addresses(); val heard = found.toMap()
            if (here != mine) refresh()
            if (here != mine || heard != seen) { mine = here; seen = heard; nextTry.clear(); wait.clear() }
            val now = SystemClock.elapsedRealtime()
            val due = c.members.filter { it.node != self && dials(c, it) && !alive(it.node, PathKind.LAN) && now >= (nextTry[it.node] ?: 0) }
            if (mine.isNotEmpty()) coroutineScope {
                due.map { m ->
                    val heardAt = heard[m.certHash]
                    val addrs = (listOfNotNull(heardAt?.first) + m.addrs).distinct()
                    wait[m.node] = ((wait[m.node] ?: 500) * 2).coerceAtMost(MAX_PAUSE_MS)
                    nextTry[m.node] = now + wait.getValue(m.node)
                    async { m.node.takeIf { quietly { lan.dial(addrs, heardAt?.second ?: m.port)?.also { attach(m, PathKind.LAN, it, null) } } != null } }
                }.awaitAll().filterNotNull().forEach(wait::remove)
            }
            delay(TICK_MS)
        }
    }

    private fun dials(c: SavedCrew, m: Member) = m.node == c.anchor || (c.anchor != self && self < m.node)

    private suspend fun keepDirect() {
        var step = 0
        var lonelySince = 0L
        while (true) {
            val c = crew ?: return
            val state = if (direct.supported) direct.state() else return
            group = state
            val now = SystemClock.elapsedRealtime()
            when {
                state?.isOwner == true && state.ssid == store.group(self).ssid -> {
                    if (c.anchor != self || c.frequency != state.frequency) {
                        edit { it.copy(anchor = self, frequency = state.frequency) }
                        refresh()
                    }
                    val friend = link.peers.value.values.firstOrNull { it.path == PathKind.WIFI_DIRECT }
                    if (friend != null && state.frequency == lan.routerFrequency && state.frequency < 2_500 && store.fiveBeside24 == null) tryFive(friend.node)
                    if (state.clients > 0 || _invite.value != null || c.members.size < 3 || lonelySince == 0L) lonelySince = now
                    else if (now - lonelySince > LONELY_MS) { direct.leave(); step = 1 }
                }
                state?.ownerAddress != null && !state.isOwner && c.members.any { it.direct?.ssid == state.ssid } -> {
                    step = 0
                    val owner = c.members.first { it.direct?.ssid == state.ssid }
                    if (!alive(owner.node, PathKind.WIFI_DIRECT)) {
                        val ok = quietly { dialOwner(state, owner)?.also { attach(owner, PathKind.WIFI_DIRECT, it, null) } } != null
                        if (ok) edit { it.copy(anchor = owner.node, frequency = state.frequency) } else direct.leave()
                    }
                }
                else -> {
                    val order = succession(c.anchor, c.members.map { it.node }, self)
                    val node = order[step++ % order.size]
                    lonelySince = 0
                    if (step > order.size) pause((1_000L * step).coerceAtMost(MAX_PAUSE_MS))
                    if (node == self) quietly { raise() }
                    else c.members.first { it.node == node }.direct?.let { g -> quietly { direct.join(g, c.frequency.takeIf { it > 0 }) } }
                }
            }
            delay(TICK_MS)
        }
    }

    /** Waits, but not longer than until this phone gets or loses a Wi-Fi address. */
    private suspend fun pause(ms: Long) {
        val before = lan.addresses()
        withTimeoutOrNull(ms) { while (lan.addresses() == before) delay(TICK_MS) }
    }

    /**
     * Next to a 2.4 GHz router some phones host a 5 GHz group at full speed and others hop between the two channels, and
     * no system flag tells which. So the first link is measured on the router's channel and then once on 5 GHz. The
     * better one is kept for good. The session stays alive meanwhile.
     */
    private suspend fun tryFive(peer: NodeId) {
        val mine = store.group(self)
        val safe = quietly { speed(peer) } ?: return
        link.dropPath(peer, PathKind.WIFI_DIRECT) // so that the wait below cannot see the old path
        direct.leave()
        val five = quietly {
            group = direct.host(mine, listOf(Radio.Band5))
            withTimeout(TRIAL_MS) {
                link.peers.first { it[peer]?.path == PathKind.WIFI_DIRECT }
                speed(peer)
            }
        }
        store.fiveBeside24 = five != null && five.beats(safe)
        Log.i("ToliLink", "Channel trial: router channel $safe, 5 GHz $five")
        if (store.fiveBeside24 == false) direct.leave() // the loop raises it on the router's channel
    }

    /** Fails when the data went over another path meanwhile. */
    private suspend fun speed(peer: NodeId): Speed {
        fun direct() = check(link.peers.value[peer]?.path == PathKind.WIFI_DIRECT)
        direct()
        return Speed(bench.echo(peer, 60).medianUs, bench.throughput(peer, 4)).also { direct() }
    }

    /** Runs a step that may fail in the field. The loop tries again, so only cancellation gets through. */
    private suspend fun <T> quietly(step: suspend () -> T): T? = try {
        step()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive() // a time limit inside the step is a failure, a cancelled loop is not
        if (e is TimeoutCancellationException) null else throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun describe() {
        val c = crew ?: return
        val state = group
        val up = link.peers.value.values.filter { it.up }
        val others = c.members.filter { it.node != self }
        val vpn = lan.vpn
        val lost = others.filter { m -> up.none { it.node == m.node } }
        val line = when {
            others.isEmpty() -> if (state != null) "Ready for another phone. Direct group on ${state.frequency} MHz" else "Ready for another phone on the same Wi-Fi"
            lost.isNotEmpty() && vpn -> "Looking for ${lost.joinToString { it.name }}. A VPN is on and can block the link"
            lost.isNotEmpty() -> "Looking for ${lost.joinToString { it.name }}"
            up.all { it.path == PathKind.WIFI_DIRECT } -> "Direct link up" + (state?.let { ", ${it.frequency} MHz" } ?: "")
            else -> "Linked over the same Wi-Fi"
        }
        _status.value = LinkStatus(line, state, vpn)
    }

    companion object {
        const val PORT = 47_800
        private const val TICK_MS = 500L
        private const val TRIAL_MS = 30_000L
        private const val DIAL_MS = 3_000
        private const val MAX_PAUSE_MS = 15_000L
        private const val LONELY_MS = 15_000L
        private const val SAVE_EVERY_MS = 60_000L
        private const val MAX_CREW = 8

        /**
         * Whose group to try, in order, when there is none. First the last anchor, then roster order. With two phones the
         * other one never raises a group, because the anchor raises its own when it comes back and nobody else would look.
         */
        internal fun succession(anchor: NodeId, members: List<NodeId>, self: NodeId): List<NodeId> =
            if (anchor == self && members.size < 3) listOf(self)
            else (listOf(anchor) + members).distinct().filter { it != self || anchor == self || members.size >= 3 }
    }
}
