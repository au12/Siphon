package com.au12.siphon.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One connection entry of a plex.tv resource. */
data class PlexConnection(
    val protocol: String, val address: String, val port: Int, val uri: String,
    val local: Boolean, val relay: Boolean, val ipv6: Boolean,
) {
    /** Lower is tried first: on the home network over HTTPS, then plain HTTP at home, then remote, relay last. */
    val rank: Int
        get() {
            val base = when {
                relay -> 4
                local -> if (protocol == "https") 0 else 1
                else -> if (protocol == "https") 2 else 3
            }
            return base * 2 + if (ipv6) 1 else 0
        }

    companion object {
        fun from(o: JsonObject) = PlexConnection(o.str("protocol") ?: "https", o.str("address") ?: "", o.int("port") ?: 32400,
            o.str("uri") ?: "", o.bool("local") ?: false, o.bool("relay") ?: false, o.bool("IPv6") ?: false)
    }
}

/** One entry of plex.tv's /api/v2/resources: a server, player or other device on the account. */
data class PlexResource(
    val name: String, val product: String?, val productVersion: String?, val clientIdentifier: String, val provides: String,
    val owned: Boolean, val accessToken: String?, val httpsRequired: Boolean, val presence: Boolean, val connections: List<PlexConnection>,
) {
    val isServer: Boolean get() = provides.split(",").contains("server")

    companion object {
        fun from(o: JsonObject) = PlexResource(o.str("name") ?: "Plex", o.str("product"), o.str("productVersion"),
            o.str("clientIdentifier") ?: "", o.str("provides") ?: "", o.bool("owned") ?: false, o.str("accessToken"),
            o.bool("httpsRequired") ?: false, o.bool("presence") ?: false, o.objects("connections").map(PlexConnection::from))

        fun parseList(text: String): List<PlexResource> = plexJson.parseToJsonElement(text).asObjectList().map(::from)
    }
}

/** A Plex Media Server the account can use, with its connections in the order to try them. */
@Serializable
data class PlexServer(
    val id: String, val name: String, val owned: Boolean, val accessToken: String, val version: String?,
    val online: Boolean, val connections: List<String>,
) {
    companion object {
        fun from(resources: List<PlexResource>, accountToken: String): List<PlexServer> = resources.filter { it.isServer }.map { r ->
            val conns = r.connections.filter { it.uri.isNotEmpty() }
                // Plain HTTP only when the server allows it and only on the home network (never over the internet).
                .filter { it.protocol == "https" || (!r.httpsRequired && (it.local || NetworkPolicy.isPrivate(it.address))) }
            val ordered = conns.withIndex().sortedWith(compareBy({ it.value.rank }, { it.index })).map { it.value.uri }
            PlexServer(r.clientIdentifier, r.name, r.owned, r.accessToken ?: accountToken, r.productVersion, r.presence, ordered)
        }
    }
}

/** Which hosts may be reached over plain HTTP: home networks, Tailscale and local names only. */
object NetworkPolicy {
    fun isPrivate(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || ('.' !in h && ':' !in h)) return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4 && h.split('.').size == 4 && parts.all { it in 0..255 }) {
            val (a, b) = parts[0] to parts[1]
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) || (a == 100 && b in 64..127)
        }
        if (':' in h) return h.startsWith("fd") || h.startsWith("fc") || h.startsWith("fe80") || h == "::1"
        return false
    }

    /** Rewrites http:// to https:// for anything that isn't on the home network. */
    fun secured(url: String): String {
        if (!url.startsWith("http://")) return url
        val host = url.removePrefix("http://").substringBefore('/').substringBefore('?').let {
            if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBeforeLast(':', it)
        }
        return if (isPrivate(host)) url else "https://" + url.removePrefix("http://")
    }
}
