package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.entities.PortForwardType

internal fun parsePortOrNull(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..65535 }

/** 0 asks the server to pick a port, which only a remote forward can do. */
internal fun parseBindPortOrNull(text: String, type: PortForwardType): Int? =
    if (type == PortForwardType.REMOTE && text == "0") 0 else parsePortOrNull(text)
