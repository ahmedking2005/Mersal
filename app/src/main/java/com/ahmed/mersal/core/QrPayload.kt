package com.ahmed.mersal.core

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Mersal QR connect payload (v1) — pure Kotlin, no Android imports, unit-tested.
 *
 * Format:
 *   mersal://connect?v=1&host=<ip>[,<ip>...]&port=<tcp port>&code=<6-digit code>&name=<url-encoded device name>
 *
 * - `host` is a comma-separated list (v1 writers emit exactly one address — the
 *   primary LAN IPv4 — but parsers MUST accept a list so future versions can
 *   advertise several interfaces without breaking old scanners).
 * - `name` is form-url-encoded (UTF-8), so Arabic device names survive.
 * - Parsing is strict about the parts that matter for safety: wrong scheme,
 *   missing/blank host, missing/blank code, or a port that is not an integer in
 *   1..65535 all reject the payload (null). Unknown extra params are ignored.
 */
object QrPayload {

    const val SCHEME = "mersal://connect"
    const val VERSION = 1

    data class Connect(
        val hosts: List<String>,
        val port: Int,
        val code: String,
        val name: String
    ) {
        /** The address a sender should dial first. */
        val primaryHost: String get() = hosts.first()
    }

    fun encode(hosts: List<String>, port: Int, code: String, name: String): String {
        require(hosts.isNotEmpty() && hosts.all { it.isNotBlank() && !it.contains(',') }) {
            "hosts must be non-empty address literals"
        }
        require(port in 1..65535) { "port out of range" }
        require(code.isNotBlank()) { "code must not be blank" }
        val hostParam = hosts.joinToString(",")
        val nameParam = URLEncoder.encode(name, Charsets.UTF_8.name())
        return "$SCHEME?v=$VERSION&host=$hostParam&port=$port&code=$code&name=$nameParam"
    }

    /** True when [text] claims to be a Mersal payload (parse() may still reject it). */
    fun isMersal(text: String): Boolean = text.trimStart().startsWith(SCHEME)

    fun parse(text: String): Connect? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(SCHEME)) return null
        val rest = trimmed.substring(SCHEME.length)
        if (rest.isNotEmpty() && !rest.startsWith("?")) return null
        val query = if (rest.startsWith("?")) rest.substring(1) else ""
        val params = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            val key = pair.substring(0, eq)
            val value = try {
                URLDecoder.decode(pair.substring(eq + 1), Charsets.UTF_8.name())
            } catch (e: Exception) {
                return null
            }
            params[key] = value
        }
        // Version: absent is tolerated (means v1); a non-numeric version is not.
        params["v"]?.let { if (it.toIntOrNull() == null) return null }

        val hosts = (params["host"] ?: return null)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (hosts.isEmpty()) return null

        val code = params["code"]?.trim().orEmpty()
        if (code.isEmpty()) return null

        val portText = params["port"] ?: return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null

        val name = params["name"]?.trim().orEmpty()
        return Connect(hosts = hosts, port = port, code = code, name = name)
    }
}
