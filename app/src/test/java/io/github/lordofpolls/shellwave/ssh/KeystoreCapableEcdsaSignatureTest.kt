package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.signature.SignatureECDSA
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

class KeystoreCapableEcdsaSignatureTest {
    private val keyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val message = "payload".toByteArray()

    private fun sign(data: ByteArray): ByteArray {
        val signer = KeystoreCapableEcdsaSignature()
        signer.initSign(keyPair.private)
        signer.update(data)
        return Buffer.PlainBuffer().putString(signer.signatureName).putString(signer.encode(signer.sign())).compactData
    }

    private fun verify(blob: ByteArray, data: ByteArray): Boolean {
        val verifier = SignatureECDSA("SHA256withECDSA", "ecdsa-sha2-nistp256")
        verifier.initVerify(keyPair.public)
        verifier.update(data)
        return verifier.verify(blob)
    }

    @Test
    fun softwareKeySignatureVerifiesWithStockSignature() {
        assertTrue(verify(sign(message), message))
    }

    private fun stockSignature(data: ByteArray): ByteArray {
        val stock = SignatureECDSA("SHA256withECDSA", "ecdsa-sha2-nistp256")
        stock.initSign(keyPair.private)
        stock.update(data)
        return Buffer.PlainBuffer().putString(stock.signatureName).putString(stock.encode(stock.sign())).compactData
    }

    private fun replacementVerifies(blob: ByteArray, data: ByteArray): Boolean {
        val padded = byteArrayOf(9, 9) + data + byteArrayOf(9)
        val verifier = KeystoreCapableEcdsaSignature()
        verifier.initVerify(keyPair.public)
        verifier.update(padded, 2, data.size)
        return verifier.verify(blob)
    }

    @Test
    fun replacementVerifiesAStockSignature() {
        assertTrue(replacementVerifies(stockSignature(message), message))
    }

    @Test
    fun replacementRejectsATamperedSignature() {
        assertFalse(replacementVerifies(stockSignature(message), "tampered".toByteArray()))
    }

    @Test
    fun signatureDoesNotVerifyForOtherData() {
        assertFalse(verify(sign(message), "other".toByteArray()))
    }

    @Test
    fun configReplacesOnlyTheNistp256Algorithm() {
        val stock = net.schmizz.sshj.DefaultConfig().keyAlgorithms.map { it.name }
        assertTrue(sshConfig(allowLegacy = true).keyAlgorithms.map { it.name } == stock)
        assertTrue(sshConfig().keyAlgorithms.first { it.name == "ecdsa-sha2-nistp256" }.create().newSignature() is KeystoreCapableEcdsaSignature)
    }
}
