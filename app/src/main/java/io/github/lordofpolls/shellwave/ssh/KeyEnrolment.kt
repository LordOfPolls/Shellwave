package io.github.lordofpolls.shellwave.ssh

import io.github.lordofpolls.shellwave.core.util.posixQuote
import javax.inject.Inject
import javax.inject.Singleton

internal const val ENROLMENT_OK_MARKER = "SHELLWAVE_ENROLL_OK"
internal const val ENROLMENT_FAIL_MARKER = "SHELLWAVE_ENROLL_FAIL"

data class KeyEnrolmentResult(val success: Boolean, val message: String)

/**
 * sshd hands the command to the account's login shell, which may be csh or fish, so that shell only
 * ever sees `sh` and two quoted words. The script must stay on one line, which csh needs, and free
 * of single quotes: fish reads the backslash in [posixQuote]'s escape differently once it is nested.
 *
 * Quotes don't protect `\` in fish or `!` in csh, and a crafted host label could use the former to
 * run its own command. Only the key's comment can contain either, so they are dropped.
 *
 * The `tail` check stops the key being glued onto a last entry that has no trailing newline.
 */
internal fun enrolmentCommand(key: String): String {
    val script =
        "f=~/.ssh/authorized_keys; mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch \"\$f\" && chmod 600 \"\$f\" && " +
                "{ grep -qxF -- \"\$1\" \"\$f\" || " +
                "{ [ -z \"\$(tail -c1 \"\$f\")\" ] || echo >> \"\$f\"; printf \"%s\\n\" \"\$1\" >> \"\$f\"; }; } && " +
                "grep -qxF -- \"\$1\" \"\$f\" && echo $ENROLMENT_OK_MARKER || echo $ENROLMENT_FAIL_MARKER"
    return "sh -c ${posixQuote(script)} sh ${posixQuote(key.filterNot { it in "\\!" })}"
}

/**
 * `ssh-copy-id` over an already-authenticated session: one POSIX shell command through
 * [ScriptRunner.runCapture] rather than a second exec path. Nothing sshj-specific lives here.
 *
 * The API takes a public key line and has no parameter through which private key material could
 * arrive. The command greps for the [posixQuote]d line before appending, so it is idempotent, and
 * it only ever appends.
 *
 * Success is decided by a marker in stdout over the exit status, and that is no shortcut.
 * `A && B || C` exits with whichever of `B`/`C` ran last, and both are `echo`, so the status is 0
 * whether the read-back found the key or not. A failed `mkdir`/`chmod`/`touch` never reaches either `echo`,
 * leaving stdout with neither marker, which also counts as failure.
 */
@Singleton
class KeyEnrolment
@Inject
constructor(private val scriptRunner: ScriptRunner) {
    /**
     * Enrolment rides on [authMethod], the host's existing authentication, instead of establishing new
     * trust. [hops] is needed because a host behind a bastion has to be dialled the way a normal
     * connect would dial it.
     */
    suspend fun enroll(
        runLabel: String,
        hostname: String,
        port: Int,
        username: String,
        authMethod: AuthMethod,
        publicKeyLine: String,
        hops: List<ProxyHop> = emptyList(),
        allowLegacyAlgorithms: Boolean = false,
    ): KeyEnrolmentResult {
        val key = publicKeyLine.trim()
        require(key.isNotEmpty() && !key.contains('\n')) { "publicKeyLine must be a single non-blank line" }

        val result =
            scriptRunner.runCapture(runLabel, hostname, port, username, authMethod, enrolmentCommand(key), hops, allowLegacyAlgorithms)
        return when {
            result.error != null -> KeyEnrolmentResult(false, result.error)
            ENROLMENT_OK_MARKER in result.stdout && ENROLMENT_FAIL_MARKER !in result.stdout ->
                KeyEnrolmentResult(true, "Key installed on $username@$hostname.")

            else ->
                KeyEnrolmentResult(
                    false,
                    buildString {
                        append("Could not confirm the key was installed (exit ${result.exitStatus ?: "unknown"}).")
                        if (result.stderr.isNotBlank()) append(" ").append(result.stderr.take(500))
                    },
                )
        }
    }
}
