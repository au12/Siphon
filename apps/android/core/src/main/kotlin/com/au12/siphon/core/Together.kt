package com.au12.siphon.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Watch Together: one person hosts, others on the same network (home Wi-Fi, a phone's hotspot or a tailnet) join,
 * and everyone plays their own copy (a download, or a stream from the server) in step. Peer to peer: no server of
 * ours relays anything. Messages are JSON, one per line, over TCP.
 */
object Together {
    const val SERVICE_TYPE = "_siphon-wt._tcp"
    const val PORT = 47300

    /**
     * "hello" (host to a new guest: what's playing), "state" (host: position and play/pause), "cmd" (guest asks the
     * host to play, pause or seek), "ping"/"pong" (round trip, to allow for the delay), "bye".
     */
    @Serializable
    data class Message(val t: String, val name: String? = null, val title: String? = null, val serverId: String? = null,
                       val ratingKey: String? = null, val playing: Boolean? = null, val pos: Double? = null, val op: String? = null,
                       val id: Int? = null) {
        companion object {
            fun state(playing: Boolean, pos: Double) = Message("state", playing = playing, pos = rounded(pos))
            fun cmd(op: String, pos: Double? = null) = Message("cmd", pos = pos?.let(::rounded), op = op)
        }
    }

    fun rounded(v: Double): Double = (v * 1000).roundToLong() / 1000.0

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** One line on the wire. */
    fun encode(m: Message): String = json.encodeToString(Message.serializer(), m) + "\n"

    fun decode(line: String): Message? {
        val t = line.trim()
        if (t.isEmpty() || t.length >= 4096) return null
        return runCatching { json.decodeFromString(Message.serializer(), t) }.getOrNull()
    }

    sealed class Action {
        object None : Action()
        object Play : Action()
        object Pause : Action()
        data class Seek(val to: Double, val play: Boolean) : Action()
    }

    /**
     * What a guest does to match the host's state, received [age] seconds ago (half the round trip). It seeks only when
     * more than [tolerance] apart, so small drift doesn't make it stutter.
     */
    fun adjust(localPosition: Double, localPlaying: Boolean, remotePosition: Double, remotePlaying: Boolean, age: Double, tolerance: Double = 1.0): Action {
        val target = if (remotePlaying) remotePosition + maxOf(0.0, age) else remotePosition
        if (abs(localPosition - target) > tolerance) return Action.Seek(rounded(target), remotePlaying)
        if (remotePlaying != localPlaying) return if (remotePlaying) Action.Play else Action.Pause
        return Action.None
    }
}
