package com.bluechat.data.identity

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bluechat.domain.identity.IdentityKeyStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the identity's private key encrypted with AES-GCM under a key that lives in the Android
 * Keystore (design §5.3). The Keystore itself cannot hold an Ed25519 key below API 33.
 *
 * The Keystore key never leaves this device, so if the encrypted blob reaches another phone
 * (a backup restored there) it cannot be opened: [load] then fails, and the app starts a new
 * identity, which is what a new phone should get. Moving an identity is §6's job.
 */
class AndroidIdentityKeyStore(context: Context) : IdentityKeyStore {

    private val prefs = context.getSharedPreferences("bluechat_identity", Context.MODE_PRIVATE)

    override fun load(): ByteArray? {
        val stored = prefs.getString(KEY_BLOB, null) ?: return null
        val blob = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    override fun save(privateKey: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val blob = cipher.iv + cipher.doFinal(privateKey)
        // commit, not apply: the key must be on disk before anything is signed with it.
        check(prefs.edit().putString(KEY_BLOB, Base64.encodeToString(blob, Base64.NO_WRAP)).commit()) {
            "Could not store the identity key"
        }
    }

    /**
     * The blob goes, and so does the Keystore key that wrapped it: leaving the wrapping key
     * behind would serve no purpose, and a fresh identity generates a new one anyway.
     */
    override fun clear() {
        check(prefs.edit().remove(KEY_BLOB).commit()) { "Could not remove the identity key" }
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun wrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "bluechat_identity_wrap"
        const val KEY_BLOB = "identity_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
