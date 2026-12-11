package mx.xiuman.marinlink

import android.app.Activity
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The unlock did not happen; [lost] when the key is gone for good and the phone must be paired again. */
class UnlockException(message: String, val lost: Boolean = false) : Exception(message)

/**
 * The private key that identifies this phone. It is made inside the Android Keystore, cannot be
 * exported, and every signature needs a fingerprint, face or the phone's PIN.
 */
object DeviceKey {
    private const val ALIAS = "marin_link_device"
    private const val ALLOWED = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** A new key pair, replacing any other; the public key as base64 DER. */
    fun create(): String {
        delete()
        val pair = try {
            try {
                generate(strongBox = true)
            } catch (e: StrongBoxUnavailableException) {
                generate(strongBox = false)
            }
        } catch (e: GeneralSecurityException) {
            throw UnlockException("Pon un bloqueo de pantalla (PIN o huella) en tu cel y vuelve a intentar.")
        } catch (e: ProviderException) {
            throw UnlockException("Este cel no pudo crear su llave segura.")
        }
        return Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
    }

    fun delete() = store.deleteEntry(ALIAS)

    private fun generate(strongBox: Boolean) =
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(
                        0, // every signature
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    )
                    .setIsStrongBoxBacked(strongBox)
                    .build(),
            )
            generateKeyPair()
        }

    /** Ask for the fingerprint or PIN and sign [message]; the signature as base64 DER. */
    suspend fun sign(activity: Activity, title: String, message: String): String {
        val signature = try {
            val key = store.getKey(ALIAS, null) as? PrivateKey
                ?: throw UnlockException("Este cel perdió su llave; vincúlalo de nuevo.", lost = true)
            Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw UnlockException("Cambió el bloqueo de tu cel; vincúlalo de nuevo.", lost = true)
        }
        val unlocked = authenticate(activity, title, signature)
        unlocked.update(message.toByteArray())
        return Base64.encodeToString(unlocked.sign(), Base64.NO_WRAP)
    }

    private suspend fun authenticate(activity: Activity, title: String, signature: Signature): Signature =
        suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setAllowedAuthenticators(ALLOWED)
                .build()
                .authenticate(
                    BiometricPrompt.CryptoObject(signature),
                    cancel,
                    activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (cont.isActive) cont.resume(result.cryptoObject!!.signature!!)
                        }

                        override fun onAuthenticationError(code: Int, text: CharSequence) {
                            if (cont.isActive) cont.resumeWithException(UnlockException(text.toString()))
                        }
                    },
                )
        }
}
