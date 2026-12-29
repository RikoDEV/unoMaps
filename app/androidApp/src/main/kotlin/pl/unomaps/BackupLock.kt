package pl.unomaps

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/* A password over a backup: AES-256-GCM, with a key made from the password by PBKDF2. */

/** What a guess at the password costs; written in the file, so that it can be raised later. */
private const val ROUNDS = 600_000
/** A file asking for more would only keep the phone busy. */
private const val MOST_ROUNDS = 5_000_000
private const val SALT_BYTES = 16
private const val IV_BYTES = 12
private const val TAG_BITS = 128
const val SHORTEST_PASSWORD = 8

class WrongPassword : Exception()

/** The backup is locked, and not with the password this phone knows. */
class NeedsPassword(val locked: LockedBackup) : Exception()

/** The key a password makes with this salt. The password itself is kept nowhere. */
class BackupKey(val key: ByteArray, val salt: ByteArray, val rounds: Int)

private fun random(bytes: Int) = ByteArray(bytes).also(SecureRandom()::nextBytes)
private fun text(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

fun backupKey(password: String, salt: ByteArray = random(SALT_BYTES), rounds: Int = ROUNDS): BackupKey {
    // One keyboard writes "ó" as a letter, another as a letter and its accent.
    val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, rounds, 256)
    return try {
        BackupKey(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, salt, rounds)
    } finally {
        spec.clearPassword()
    }
}

private fun cipher(mode: Int, key: ByteArray, iv: ByteArray) =
    Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv)) }

/** The text of a backup as a file only `key` opens. */
fun lockBackup(backup: String, key: BackupKey): String {
    val iv = random(IV_BYTES)
    val data = cipher(Cipher.ENCRYPT_MODE, key.key, iv).doFinal(backup.toByteArray())
    return JSONObject().put("app", "unoMaps").put("format", BACKUP_FORMAT).put(
        "locked",
        JSONObject().put("salt", text(key.salt)).put("rounds", key.rounds).put("iv", text(iv)).put("data", text(data)),
    ).toString()
}

class LockedBackup(val salt: ByteArray, val rounds: Int, private val iv: ByteArray, private val data: ByteArray) {
    /** The text inside. A wrong password and a damaged file cannot be told apart. */
    fun open(key: BackupKey): String = try {
        cipher(Cipher.DECRYPT_MODE, key.key, iv).doFinal(data).decodeToString()
    } catch (_: GeneralSecurityException) {
        throw WrongPassword()
    }

    fun madeWith(key: BackupKey) = key.rounds == rounds && key.salt.contentEquals(salt)

    companion object {
        /** Null for a file without a password. */
        fun of(file: String): LockedBackup? {
            val outer = runCatching { JSONObject(file) }.getOrNull()?.takeIf { it.optString("app") == "unoMaps" } ?: return null
            val locked = outer.optJSONObject("locked") ?: return null
            if (outer.optInt("format") > BACKUP_FORMAT) throw NewerBackup()
            fun bytes(name: String) =
                runCatching { Base64.getDecoder().decode(locked.getString(name)) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: throw NotABackup()
            val rounds = locked.optInt("rounds")
            if (rounds !in 1..MOST_ROUNDS) throw NotABackup()
            return LockedBackup(bytes("salt"), rounds, bytes("iv"), bytes("data"))
        }
    }
}
