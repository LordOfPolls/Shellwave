package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.feature.home.looksLikeAddress
import io.github.lordofpolls.shellwave.feature.home.parseAddress

/** The host form's address fields, as typed. */
internal data class AddressFields(val hostname: String, val port: String, val username: String) {
    /** Spreads an address pasted into [hostname] over the three fields; anything else is left alone. */
    fun split(): AddressFields {
        if (!looksLikeAddress(hostname)) return this
        val parsed = parseAddress(hostname) ?: return this
        return AddressFields(parsed.host, parsed.port?.toString() ?: port, parsed.username ?: username)
    }
}

internal fun isUnreadableAddress(hostname: String): Boolean =
    looksLikeAddress(hostname) && parseAddress(hostname) == null
