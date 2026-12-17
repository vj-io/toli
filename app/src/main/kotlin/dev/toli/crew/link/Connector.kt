package dev.toli.crew.link

import android.content.Context
import android.os.SystemClock
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.Friend
import dev.toli.core.link.Member
import dev.toli.core.link.PairTicket
import dev.toli.core.link.PathKind
import dev.toli.core.link.PathPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** One line for the user, and the group for the details view. */
data class LinkStatus(val line: String = "Not in a crew", val direct: DirectState? = null, val vpn: Boolean = false)

class LinkFailed(message: String) : Exception(message)

/**
 * Finds the crew's phones and keeps sockets to them open over every path that works. The engine decides which path carries data.
 *
 * Who does what: the anchor raises the Wi-Fi Direct group and everybody else dials it, also over the LAN. Between two
 * phones that are not the anchor, the one with the smaller node id dials. When the anchor is gone, the crew regroups
 * under the next phone in roster order, which every phone already knows.
 */
class Connector(context: Context, private val link: PathPort, private val store: LinkStore) {
    private val self = link.identity.node
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val direct = WifiDirectPath(context)
    private val lan = LanPath(context)
    private val finder = LanFinder(context)

    private val _status = MutableStateFlow(LinkStatus())
    val status: StateFlow<LinkStatus> = _status.asStateFlow()
    private val _invite = MutableStateFlow<Invite?>(null)
    /** The invitation to show as a QR code while pairing is open. It changes after each phone that used it. */
    val invite: StateFlow<Invite?> = _invite.asStateFlow()

    /** Serialises host, join, resume and leave. */
    private val turn = Mutex()
    private var door: Door? = null
    private var jobs: Job? = null
    @Volatile private var crew: SavedCrew? = null
    /** Sockets this phone dialled. The engine closes a socket when its path is dead. */
    private val dialled = ConcurrentHashMap<Pair<NodeId, PathKind>, Socket>()
    private val found = ConcurrentHashMap<Hash, Pair<String, Int>>()

    /** Raises this phone's group and opens pairing. Safe to call again to open pairing for the next phone. */
    suspend fun host(): Invite = turn.withLock {
        val c = crew
        if (c != null && c.anchor != self) {
            throw LinkFailed("Add phones from ${c.members.firstOrNull { it.node == c.anchor }?.name ?: "the other phone"}. It holds this crew together.")
        }
        say("Starting the link")
        open()
        val group = runCatching { direct.host(store.group(self), radiosFor(lan.routerFrequency, lan.dualBand)) }
            .onFailure { if (it is CancellationException) throw it }
        if (group.isFailure && lan.addresses().isEmpty()) {
            if (c == null) shut()
            throw LinkFailed("Turn on Wi-Fi to add a phone. ${group.exceptionOrNull()?.message.orEmpty()}".trim())
        }
        save(SavedCrew(self, c?.members ?: listOf(me()), group.getOrNull()?.frequency ?: 0))
        if (jobs == null) jobs = keep()
        fresh(group.getOrNull())
    }

    /** Stops offering invitations. Phones that are in the crew stay. */
    fun closePairing() {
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
        if (!isOff()) shut()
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
        save(SavedCrew(host.node, listOf(host, me()), invite.frequency))
        jobs = keep()
        host.node
    }

    /**
     * Dials LAN and Wi-Fi Direct at the same time. The ticket is good for one use, so the first socket pairs and the
     * second waits for it, then comes in as a friend.
     */
    private suspend fun firstPath(host: Member, invite: Invite) {
        val up = CompletableDeferred<Unit>()
        val pairing = Mutex()
        val errors = ArrayList<Throwable>()
        suspend fun attempt(kind: PathKind, dial: suspend () -> Socket?) {
            try {
                val socket = dial() ?: throw LinkFailed("${host.name} does not answer")
                pairing.withLock { attach(host, kind, socket, if (up.isCompleted) null else invite.ticket) }
                up.complete(Unit)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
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
            val why = synchronized(errors) { errors.joinToString(". ") { it.message ?: it.javaClass.simpleName } }
            up.completeExceptionally(LinkFailed("Could not join ${host.name}. $why"))
        }
        try {
            up.await()
        } catch (e: Throwable) {
            tries.cancelAndJoin()
            throw e
        }
    }

    /** Follows the Lead's roster: whom to reach, how to trust them, and which group this phone raises if it must. The Lead calls it too. */
    fun use(roster: CrewMsg.Roster) {
        val c = crew ?: return
        val members = roster.members.take(MAX_CREW).mapNotNull { it.checked() }
        if (members.none { it.node == self }) return
        members.forEach { m ->
            if (m.node == self) m.direct?.let { store.setGroup(self, it) }
            else if (store.all().none { it.node == m.node && it.certHash == m.certHash }) store.put(Friend(m.node, m.name, m.certHash))
        }
        val next = c.copy(members = members.map { if (it.node == self) me() else it })
        if (next != c) save(next)
    }

    /** This phone and everyone in its crew, for the Lead's roster. The Lead names the group each phone would raise. */
    fun members(): List<Member> = crew?.members.orEmpty().map { m ->
        if (m.node == self) me() else m.copy(direct = m.direct ?: store.group(m.node), addrs = found[m.certHash]?.let { listOf(it.first) } ?: m.addrs)
    }

    /** Goes back to the last crew after the app was restarted. False when there is none or it is too old. */
    suspend fun resume(maxAgeMs: Long = 15 * 60_000): Boolean = turn.withLock {
        if (!isOff()) return true
        val c = store.crew?.takeIf { System.currentTimeMillis() - it.at in 0..maxAgeMs } ?: return false
        open()
        crew = c
        jobs = keep()
        true
    }

    /** Leaves the crew. Paired phones stay known. */
    suspend fun leave() = turn.withLock {
        crew?.members?.forEach { if (it.node != self) link.close(it.node, "left") }
        store.crew = null
        shut()
        say("Not in a crew")
    }

    // ---- inside ----

    private fun isOff() = door == null
    private fun say(line: String) { _status.value = _status.value.copy(line = line) }
    private fun me() = Member(self, link.identity.name, link.identity.certHash, lan.addresses(), door?.port ?: Door.PORT, store.group(self))
    private fun save(c: SavedCrew) { c.copy(at = System.currentTimeMillis()).let { crew = it; store.crew = it } }

    private fun open() {
        if (door != null) return
        val d = Door().also { door = it }
        link.accept(d.lan, PathKind.LAN)
        link.accept(d.direct, PathKind.WIFI_DIRECT)
        finder.start(link.identity.certHash, d.port, { store.all().map { it.certHash } }) { cert, addr, port -> found[cert] = addr to port }
    }

    private suspend fun shut() {
        jobs?.cancelAndJoin(); jobs = null
        closePairing()
        crew = null
        finder.stop()
        door?.close(); door = null
        dialled.values.forEach { runCatching { it.close() } }; dialled.clear()
        found.clear()
        direct.leave()
    }

    private fun fresh(group: DirectState?): Invite {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))
        val raised = group?.takeIf { it.isOwner }
        val ticket = PairTicket(
            name = link.identity.name, cert = link.identity.certHash, token = token, port = door!!.port,
            addrs = lan.addresses(), direct = raised?.let { store.group(self) },
        )
        link.offer(ticket)
        return Invite(ticket, raised?.frequency ?: 0).also { _invite.value = it }
    }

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
        launch { link.inbox.collect { m -> (m.msg as? CrewMsg.Roster)?.let { if (it.lead == m.from) use(it) } } }
        launch { link.pairRequests.collect { if (_invite.value != null) fresh(direct.state()) } }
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
                .mapNotNull { p -> store.all().firstOrNull { it.node == p.node }?.let { Member(it.node, p.name, it.certHash, port = Door.PORT, direct = store.group(it.node)) } }
            val now = SystemClock.elapsedRealtime()
            if (new.isNotEmpty() || (here.isNotEmpty() && now - savedAt > SAVE_EVERY_MS)) { save(c.copy(members = c.members + new)); savedAt = now }
            delay(TICK_MS)
        }
    }

    private suspend fun keepLan() {
        val nextTry = HashMap<NodeId, Long>(); val wait = HashMap<NodeId, Long>()
        var mine = emptyList<String>(); var seen = emptyMap<Hash, Pair<String, Int>>()
        while (true) {
            val c = crew ?: return
            val here = lan.addresses(); val heard = found.toMap()
            if (here != mine || heard != seen) {
                mine = here; seen = heard; nextTry.clear(); wait.clear()
                if (_invite.value != null) fresh(direct.state())
            }
            val now = SystemClock.elapsedRealtime()
            if (mine.isNotEmpty()) coroutineScope {
                c.members.filter { it.node != self && dials(c, it) && !alive(it.node, PathKind.LAN) && now >= (nextTry[it.node] ?: 0) }.forEach { m ->
                    val heardAt = heard[m.certHash]
                    val addrs = (listOfNotNull(heardAt?.first) + m.addrs).distinct()
                    val pause = ((wait[m.node] ?: 500) * 2).coerceAtMost(MAX_PAUSE_MS)
                    wait[m.node] = pause; nextTry[m.node] = now + pause
                    if (addrs.isNotEmpty()) launch {
                        val ok = quietly { lan.dial(addrs, heardAt?.second ?: m.port)?.also { attach(m, PathKind.LAN, it, null) } } != null
                        if (ok) synchronized(wait) { wait.remove(m.node) }
                    }
                }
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
            val now = SystemClock.elapsedRealtime()
            when {
                state?.isOwner == true && state.ssid == store.group(self).ssid -> {
                    if (c.anchor != self || c.frequency != state.frequency) save(c.copy(anchor = self, frequency = state.frequency))
                    if (state.clients > 0 || _invite.value != null || c.members.size < 3 || lonelySince == 0L) lonelySince = now
                    else if (now - lonelySince > LONELY_MS) { direct.leave(); step = 1 }
                }
                state?.ownerAddress != null && c.members.any { it.direct?.ssid == state.ssid } -> {
                    step = 0
                    val owner = c.members.first { it.direct?.ssid == state.ssid }
                    if (!alive(owner.node, PathKind.WIFI_DIRECT)) {
                        val ok = quietly { dialOwner(state, owner)?.also { attach(owner, PathKind.WIFI_DIRECT, it, null) } } != null
                        if (ok) { if (c.anchor != owner.node) save(c.copy(anchor = owner.node, frequency = state.frequency)) }
                        else direct.leave()
                    }
                }
                else -> {
                    val order = succession(c.anchor, c.members.map { it.node }, self)
                    val node = order[step++ % order.size]
                    lonelySince = 0
                    if (step > order.size) delay((1_000L * step).coerceAtMost(MAX_PAUSE_MS))
                    if (node == self) quietly { direct.host(store.group(self), radiosFor(lan.routerFrequency, lan.dualBand)) }
                    else c.members.first { it.node == node }.direct?.let { g -> quietly { direct.join(g, c.frequency.takeIf { it > 0 }) } }
                }
            }
            delay(TICK_MS)
        }
    }

    /** Runs a step that may fail in the field. The loop tries again, so only cancellation gets through. */
    private suspend fun <T> quietly(step: suspend () -> T): T? = try {
        step()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun describe() {
        val c = crew ?: return
        val state = if (direct.supported) direct.state() else null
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
        private const val TICK_MS = 1_000L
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
