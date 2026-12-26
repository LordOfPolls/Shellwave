package io.github.lordofpolls.shellwave.feature.home

import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.feature.host.parsePortOrNull

private const val DEFAULT_PORT = 22
private const val DEFAULT_USERNAME = "root"

data class QuickConnectTarget(val username: String, val host: String, val port: Int) : java.io.Serializable

/** What the text itself gave: null [username] or [port] means it named none. */
internal data class ParsedAddress(val username: String?, val host: String, val port: Int?)

private const val SSH_SCHEME = "ssh://"
private val SSH_COMMAND = Regex("^ssh\\s+", RegexOption.IGNORE_CASE)
private val SPACED_AT = Regex("\\s*@\\s*")
private val WHITESPACE = Regex("\\s+")

/** Missing user defaults to `root`, missing port to 22. Null for blank or unparseable input. */
fun parseQuickConnect(text: String): QuickConnectTarget? =
    parseAddress(text)?.let {
        QuickConnectTarget(it.username ?: DEFAULT_USERNAME, it.host, it.port ?: DEFAULT_PORT)
    }

/** Tells an attempt at an address or SSH command apart from a plain hostname or search text. */
internal fun looksLikeAddress(text: String): Boolean {
    val trimmed = text.trim()
    return '@' in trimmed || trimmed.startsWith(SSH_SCHEME, ignoreCase = true) || SSH_COMMAND.containsMatchIn(trimmed)
}

/** `[user@]host[:port]`, an `ssh://` URL, or an `ssh` command using no options beyond `-p` and `-l`. */
internal fun parseAddress(text: String): ParsedAddress? {
    val trimmed = text.trim()
    val command = SSH_COMMAND.find(trimmed)
    val words = trimmed.substring(command?.value?.length ?: 0).replace(SPACED_AT, "@").split(WHITESPACE)
    if (command == null) return words.singleOrNull()?.let(::parseDestination)

    var destination: String? = null
    var username: String? = null
    var port: Int? = null
    val left = words.iterator()
    fun value() = if (left.hasNext()) left.next() else null
    while (left.hasNext()) {
        val word = left.next()
        when {
            word.startsWith("-p") -> port = parsePortOrNull(word.drop(2).ifEmpty { value().orEmpty() }) ?: return null
            word == "-l" -> username = value() ?: return null
            word.startsWith("-") || destination != null -> return null
            else -> destination = word
        }
    }
    val parsed = destination?.let(::parseDestination) ?: return null
    return parsed.copy(username = parsed.username ?: username, port = port ?: parsed.port)
}

private fun parseDestination(word: String): ParsedAddress? {
    val url = word.startsWith(SSH_SCHEME, ignoreCase = true)
    val address = if (url) word.drop(SSH_SCHEME.length).removeSuffix("/") else word
    val atIndex = address.lastIndexOf('@')
    val username = if (atIndex >= 0) address.substring(0, atIndex) else ""
    // A password in a URL is refused rather than silently sent as part of the username.
    if (url && (':' in username || '/' in address)) return null
    val rest = address.substring(atIndex + 1)

    // A second colon means an IPv6 literal, which only carries a port in the [addr]:port form.
    val colonIndex = rest.lastIndexOf(':').takeIf { it == rest.indexOf(':') || rest.getOrNull(it - 1) == ']' } ?: -1
    val host = if (colonIndex >= 0) rest.substring(0, colonIndex) else rest
    if (host.isEmpty()) return null
    val portText = if (colonIndex >= 0) rest.substring(colonIndex + 1) else ""
    val digits = portText.removePrefix("-")
    val numeric = digits.isNotEmpty() && digits.all(Char::isDigit)
    val port = if (numeric) parsePortOrNull(portText) ?: return null else null

    return ParsedAddress(username.ifBlank { null }, host, port)
}

/**
 * Lets quick connect offer a stored credential instead of asking for a password saved months ago.
 *
 * Matching is on the connection triple, never the label: a label is a nickname the user is free to
 * type into the box, and matching on it would connect somewhere other than what they typed.
 * Hostname compares case-insensitively because DNS is, username case-sensitively because POSIX is,
 * port exactly.
 *
 * All matches, never just the first: two saved hosts can point at one address with different
 * settings, so the caller has to let the user choose.
 */
fun savedHostsMatching(target: QuickConnectTarget, hosts: List<HostEntity>): List<HostEntity> =
    hosts.filter {
        it.hostname.equals(target.host, ignoreCase = true) &&
                it.port == target.port &&
                it.username == target.username
    }
