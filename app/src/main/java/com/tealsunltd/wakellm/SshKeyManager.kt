package com.tealsunltd.wakellm

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.EdDSAPrivateKey
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.SecureRandom

/**
 * Ed25519 keypair for SSH. The private half is a 32-byte seed stored in
 * EncryptedSharedPreferences, whose master key lives in the Android
 * Keystore — so the key material is encrypted at rest and never leaves
 * the phone. The public half is shown in the app for copying into the
 * PC's authorized_keys.
 */
object SshKeyManager {
    private const val KEY_SEED = "ed25519_seed_b64"
    private const val KEY_PUBLIC = "ed25519_public_openssh"

    private fun securePrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            "wake_llm_ssh_key",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /** Generates the keypair on first launch, then returns the stored one. */
    fun ensureKeyPair(context: Context): KeyPair {
        val prefs = securePrefs(context)
        val seedB64 = prefs.getString(KEY_SEED, null)
        val seed = if (seedB64 != null) {
            Base64.decode(seedB64, Base64.NO_WRAP)
        } else {
            val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
            prefs.edit()
                .putString(KEY_SEED, Base64.encodeToString(fresh, Base64.NO_WRAP))
                .putString(KEY_PUBLIC, publicKeyOpenSsh(fresh))
                .apply()
            fresh
        }
        return keyPairFromSeed(seed)
    }

    fun getPublicKeyOpenSsh(context: Context): String {
        ensureKeyPair(context)
        return securePrefs(context).getString(KEY_PUBLIC, "") ?: ""
    }

    fun keyPairFromSeed(seed: ByteArray): KeyPair {
        val spec = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
        val priv = EdDSAPrivateKey(EdDSAPrivateKeySpec(seed, spec))
        val pub = EdDSAPublicKey(EdDSAPublicKeySpec(priv.abyte, spec))
        return KeyPair(pub, priv)
    }

    fun publicKeyOpenSsh(seed: ByteArray): String {
        val kp = keyPairFromSeed(seed)
        val pubBytes = (kp.public as EdDSAPublicKey).abyte
        return "ssh-ed25519 " +
            Base64.encodeToString(sshWireEncode("ssh-ed25519", pubBytes), Base64.NO_WRAP) +
            " wake-llm"
    }

    /** SSH wire format for a public key: string algorithm + string key bytes. */
    fun sshWireEncode(algorithm: String, keyBytes: ByteArray): ByteArray {
        val alg = algorithm.toByteArray(Charsets.US_ASCII)
        val buf = ByteBuffer.allocate(4 + alg.size + 4 + keyBytes.size)
        buf.putInt(alg.size)
        buf.put(alg)
        buf.putInt(keyBytes.size)
        buf.put(keyBytes)
        return buf.array()
    }
}
