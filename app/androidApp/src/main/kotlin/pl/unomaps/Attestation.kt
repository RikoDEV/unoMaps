package pl.unomaps

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest

/**
 * One name per phone and day, so that the issuer cannot link one day to the next. It comes from the Android ID, which
 * survives clearing the app's data, so doing that does not buy a second batch of tokens.
 */
@SuppressLint("HardwareIds")
fun deviceName(context: Context, day: Long): String {
    val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
    return MessageDigest.getInstance("SHA-256").digest("unomaps|$day|$id".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/**
 * The certificates by which the phone's secure hardware vouches for a key made for `challenge`, or none if this phone
 * cannot: then an issuer that requires attestation refuses it.
 */
fun attestation(challenge: ByteArray): List<String> {
    val alias = "attestation"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    return try {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(challenge)
                .build(),
        )
        generator.generateKeyPair()
        store.getCertificateChain(alias).orEmpty().map { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }
    } catch (failed: Exception) {
        Log.w("unoMaps", "this phone gives no key attestation", failed)
        emptyList()
    } finally {
        // Only the certificates are wanted.
        store.deleteEntry(alias)
    }
}
