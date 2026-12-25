package io.github.lordofpolls.shellwave.ssh

import com.hierynomus.sshj.key.KeyAlgorithms
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.signature.Signature
import net.schmizz.sshj.signature.SignatureECDSA
import java.security.PrivateKey
import java.security.PublicKey

private const val ECDSA_P256 = "ecdsa-sha2-nistp256"
private const val SHA256_WITH_ECDSA = "SHA256withECDSA"

/**
 * BouncyCastle sits at provider position 1 for sshj, so sshj's own signature asks it by name and it
 * cannot sign with a Keystore key (no `getS()`, null `getEncoded()`). A provider-less
 * [java.security.Signature] defers selection to `initSign`, which skips BC for a key it rejects.
 */
internal class KeystoreCapableEcdsaSignature : Signature {
    private val stock = SignatureECDSA(SHA256_WITH_ECDSA, ECDSA_P256)
    private val signer = java.security.Signature.getInstance(SHA256_WITH_ECDSA)

    override fun getSignatureName() = ECDSA_P256
    private var verifying = false

    override fun initVerify(publicKey: PublicKey) {
        stock.initVerify(publicKey)
        verifying = true
    }

    override fun initSign(privateKey: PrivateKey) {
        signer.initSign(privateKey)
        verifying = false
    }

    override fun update(data: ByteArray) = if (verifying) stock.update(data) else signer.update(data)
    override fun update(data: ByteArray, off: Int, len: Int) =
        if (verifying) stock.update(data, off, len) else signer.update(data, off, len)
    override fun sign(): ByteArray = signer.sign()
    override fun encode(signature: ByteArray): ByteArray = stock.encode(signature)
    override fun verify(signature: ByteArray): Boolean = stock.verify(signature)
}

private val keystoreCapableEcdsaFactory = object : Factory.Named<Signature> {
    override fun getName() = ECDSA_P256
    override fun create(): Signature = KeystoreCapableEcdsaSignature()
}

internal fun sshConfig(allowLegacy: Boolean = false) = DefaultConfig().apply {
    keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
    keyAlgorithms = keyAlgorithms.map {
        if (it.name == ECDSA_P256) {
            KeyAlgorithms.Factory(ECDSA_P256, keystoreCapableEcdsaFactory, KeyType.ECDSA256)
        } else {
            it
        }
    }
    if (!allowLegacy) {
        keyExchangeFactories = keyExchangeFactories.filterNot { it.name == "diffie-hellman-group1-sha1" }
        keyAlgorithms = keyAlgorithms.filterNot { it.name.startsWith("ssh-dss") }
        cipherFactories = cipherFactories.filterNot { it.name.startsWith("arcfour") }
        macFactories = macFactories.filterNot { "md5" in it.name }
    }
}

internal fun newSshClient(chain: ProxyChain, allowLegacy: Boolean = false): SSHClient =
    object : SSHClient(sshConfig(allowLegacy)) {
        // Runs once the socket exists but before the ident exchange, which would block forever on a
        // silent server if the chain was disconnected before the socket did.
        override fun onConnect() {
            chain.checkOpen()
            super.onConnect()
        }
    }
