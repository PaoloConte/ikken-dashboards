package ikken.server

import java.net.InetAddress

/**
 * Reverse proxies whose `X-Forwarded-For` is believed (ADR 0018 §3): IP addresses and CIDR ranges, IPv4 and IPv6.
 */
data class TrustedProxies(private val ranges: List<Range>) {
    data class Range(val network: InetAddress, val prefixBits: Int) {
        operator fun contains(address: InetAddress): Boolean {
            val candidate = address.address
            val bytes = network.address
            if (candidate.size != bytes.size) return false
            val wholeBytes = prefixBits / 8
            val restMask = 0xFF shl (8 - prefixBits % 8) and 0xFF
            return (0 until wholeBytes).all { candidate[it] == bytes[it] } &&
                (restMask == 0 || candidate[wholeBytes].toInt() and restMask == bytes[wholeBytes].toInt() and restMask)
        }
    }

    /**
     * The client address of a request from the TCP [peer]. When the peer is trusted, the `X-Forwarded-For` entries
     * are read from the right — each was appended by the proxy after it — up to the first that is not a trusted
     * proxy; entries further left are whatever the client sent. An entry may carry a port (`1.2.3.4:5678`,
     * `[2001:db8::1]:443`), which is dropped. A malformed entry on the way gives the peer; a chain of trusted addresses
     * only gives its origin, the leftmost.
     */
    fun clientAddress(peer: String, forwardedFor: List<String>): String {
        if (!isTrusted(literal(peer))) return peer
        val chain = forwardedFor.flatMap { it.split(',') }.map { literal(withoutPort(it.trim())) }.asReversed()
        val trusted = chain.takeWhile(::isTrusted)
        return when {
            trusted.size < chain.size -> chain[trusted.size]?.hostAddress
            else -> trusted.lastOrNull()?.hostAddress
        } ?: peer
    }

    private fun isTrusted(address: InetAddress?) = address != null && ranges.any { address in it }

    companion object {
        /** Comma-separated value of `IKKEN_TRUSTED_PROXIES`; fails on anything that is not an address or a CIDR range. */
        fun parse(value: String?): TrustedProxies =
            TrustedProxies(value.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::parseRange))

        private fun parseRange(text: String): Range {
            val network = literal(text.substringBefore('/'))
            val maxBits = (network?.address?.size ?: 0) * 8
            val prefixBits = if ('/' in text) text.substringAfter('/').toIntOrNull() else maxBits
            require(network != null && prefixBits != null && prefixBits in 0..maxBits) {
                "IKKEN_TRUSTED_PROXIES: '$text' is not an IP address or a CIDR range"
            }
            return Range(network, prefixBits)
        }

        private val IPV4_WITH_PORT = Regex("""([0-9.]+):\d{1,5}""")
        private val BRACKETED_IPV6 = Regex("""\[([0-9A-Fa-f:.]+)](?::\d{1,5})?""")

        /** The address part of an `X-Forwarded-For` entry; anything else is returned as it is, for [literal] to judge. */
        private fun withoutPort(entry: String): String =
            (IPV4_WITH_PORT.matchEntire(entry) ?: BRACKETED_IPV6.matchEntire(entry))?.groupValues?.get(1) ?: entry

        /** Never resolves names: a host name is not an address. */
        private fun literal(text: String): InetAddress? =
            try {
                InetAddress.ofLiteral(text)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}
