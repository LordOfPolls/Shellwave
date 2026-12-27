package io.github.lordofpolls.shellwave.core.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CredentialDao {
    @Query("SELECT * FROM credentials WHERE id = :id")
    suspend fun getById(id: Long): CredentialEntity?

    @Query("SELECT * FROM credentials ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<CredentialEntity>>

    @Insert
    suspend fun insert(credential: CredentialEntity): Long

    /** In place: a re-insert would change the id and break every host pointing at it. */
    @Update
    suspend fun update(credential: CredentialEntity)

    /** Column-targeted, not a read-modify-write [update]: leaves the sealed fields structurally untouched and can't race a concurrent reseal onto them. */
    @Query("UPDATE credentials SET certificate = :certificate WHERE id = :id")
    suspend fun setCertificate(id: Long, certificate: String?)

    /** Column-targeted for the same reason as [setCertificate]: renaming a key must never carry a stale copy of the sealed columns back over a reseal. */
    @Query("UPDATE credentials SET label = :label WHERE id = :id")
    suspend fun setLabel(id: Long, label: String?)

    /** For the vault's reseal: a full-row [update] from a copy read before the prompt would undo a label, certificate or confirmation switch changed meanwhile. */
    @Query(
        "UPDATE credentials SET keystoreAlias = :keystoreAlias, secretIv = :secretIv, " +
            "secretCiphertext = :secretCiphertext, passphraseIv = :passphraseIv, " +
            "passphraseCiphertext = :passphraseCiphertext WHERE id = :id",
    )
    suspend fun updateSealed(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
    )

    @Query("UPDATE credentials SET confirmEachSignature = :on WHERE id = :id")
    suspend fun setConfirmEachSignature(id: Long, on: Boolean)

    /** Only while the row still names [expectedAlias] (`IS`, so null matches). Returns the rows changed. */
    @Query(
        "UPDATE credentials SET keystoreAlias = :alias, publicKeyText = :publicKeyText, certificate = NULL " +
            "WHERE id = :id AND keystoreAlias IS :expectedAlias",
    )
    suspend fun replaceHardwareKey(id: Long, expectedAlias: String?, alias: String, publicKeyText: String): Int

    /**
     * Gives a config-imported key its secret, keeping the label, confirmation switch and, unless
     * [certificate] is given, certificate. Only while the row still has no secret; returns the rows changed.
     */
    @Query(
        "UPDATE credentials SET keystoreAlias = :keystoreAlias, secretIv = :secretIv, " +
            "secretCiphertext = :secretCiphertext, passphraseIv = :passphraseIv, " +
            "passphraseCiphertext = :passphraseCiphertext, certificate = COALESCE(:certificate, certificate) " +
            "WHERE id = :id AND type = 'PRIVATE_KEY' AND secretCiphertext IS NULL",
    )
    suspend fun fillEmptyKey(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
        certificate: String?,
    ): Int

    /** A new key into an empty row, only while it still holds [expectedPublicKeyText]; returns the rows changed. */
    @Query(
        "UPDATE credentials SET keystoreAlias = :keystoreAlias, secretIv = :secretIv, " +
            "secretCiphertext = :secretCiphertext, passphraseIv = NULL, passphraseCiphertext = NULL, " +
            "publicKeyText = :publicKeyText, certificate = NULL " +
            "WHERE id = :id AND type = 'PRIVATE_KEY' AND secretCiphertext IS NULL " +
            "AND publicKeyText IS :expectedPublicKeyText",
    )
    suspend fun replaceEmptyKey(
        id: Long,
        expectedPublicKeyText: String?,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        publicKeyText: String,
    ): Int

    @Delete
    suspend fun delete(credential: CredentialEntity)

    /** [before] spares a password sealed by a save whose host row isn't inserted yet. */
    @Query(
        "DELETE FROM credentials WHERE type = 'PASSWORD' AND createdAt < :before " +
            "AND NOT EXISTS (SELECT 1 FROM hosts WHERE hosts.credentialId = credentials.id)",
    )
    suspend fun deleteUnusedPasswords(before: Long)
}
