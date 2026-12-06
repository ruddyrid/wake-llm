package com.tealsunltd.wakellm

import android.content.Context
import android.util.Base64
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Security
import java.util.concurrent.TimeUnit

/**
 * Full shutdown of the gaming PC over SSH: `shutdown /s /t 0`.
 * Key auth only — no password anywhere. First connection to the PC shows
 * the host key fingerprint for the user to accept (TOFU); accepted
 * fingerprints are stored in private prefs.
 */
object SshPowerOff {

    private const val SHUTDOWN_COMMAND = "shutdown /s /t 0"
    private const val SLEEP_COMMAND =
        "powershell.exe -NoProfile -NonInteractive -Command \"Add-Type -AssemblyName System.Windows.Forms; if (-not [System.Windows.Forms.Application]::SetSuspendState([System.Windows.Forms.PowerState]::Suspend, \$false, \$false)) { exit 1 }\""

    sealed class Result {
        object Success : Result()
        data class HostKeyUnknown(val fingerprint: String) : Result()
        data class Failure(val message: String) : Result()
    }

    fun powerOff(context: Context, settings: AppSettings): Result =
        execute(context, settings, SHUTDOWN_COMMAND)

    fun sleep(context: Context, settings: AppSettings): Result =
        execute(context, settings, SLEEP_COMMAND)

    private fun execute(context: Context, settings: AppSettings, command: String): Result {
        val keyPair = try {
            SshKeyManager.ensureKeyPair(context)
        } catch (e: Exception) {
            return Result.Failure("Could not load SSH key: ${e.message}")
        }
        val verifier = Verifier(context)
        // Android's built-in BC provider lacks X25519 on some API levels.
        // SSHJ pins to BC, so replace that provider with the bundled version
        // only when the platform implementation cannot do the SSH key exchange.
        val bcName = BouncyCastleProvider.PROVIDER_NAME
        val currentBc = Security.getProvider(bcName)
        if (currentBc?.getService("KeyAgreement", "X25519") == null) {
            Security.removeProvider(bcName)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
        SecurityUtils.setSecurityProvider(bcName)
        val client = SSHClient()
        return try {
            client.addHostKeyVerifier(verifier)
            client.connect(settings.pcIp, settings.sshPort)
            client.authPublickey(settings.sshUser, KeyPairWrapper(keyPair))
            client.startSession().use { session ->
                val cmd = session.exec(command)
                try {
                    cmd.join(10, TimeUnit.SECONDS)
                } catch (e: Exception) {
                    // The PC powers off mid-command; a dropped connection
                    // here usually means the requested power action worked.
                    return Result.Success
                }
                val exitStatus = cmd.exitStatus
                if (exitStatus != null && exitStatus != 0) {
                    return Result.Failure("Remote command exited with status $exitStatus")
                }
            }
            Result.Success
        } catch (e: Exception) {
            val fp = verifier.presentedFingerprint
            if (fp != null && !verifier.known) {
                Result.HostKeyUnknown(fp)
            } else {
                Result.Failure(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            try {
                client.disconnect()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    fun acceptHostKey(context: Context, host: String, port: Int, fingerprint: String) {
        context.getSharedPreferences("wake_llm_hosts", Context.MODE_PRIVATE)
            .edit()
            .putString("$host:$port", fingerprint)
            .apply()
    }

    private class Verifier(context: Context) : HostKeyVerifier {
        private val prefs = context.getSharedPreferences("wake_llm_hosts", Context.MODE_PRIVATE)
        var presentedFingerprint: String? = null
            private set
        var known = false
            private set

        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val fp = fingerprintOf(key)
            presentedFingerprint = fp
            val stored = prefs.getString("$hostname:$port", null)
            known = (stored == fp)
            return known
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> {
            return emptyList()
        }
    }

    /** OpenSSH-style SHA256 fingerprint, e.g. "SHA256:AbCd...". */
    fun fingerprintOf(key: PublicKey): String {
        return try {
            val buf = Buffer.PlainBuffer()
            buf.putPublicKey(key)
            val wire = buf.compactData
            val digest = MessageDigest.getInstance("SHA-256").digest(wire)
            "SHA256:" + Base64.encodeToString(
                digest,
                Base64.NO_WRAP or Base64.NO_PADDING
            )
        } catch (e: Exception) {
            "unavailable (${e.message})"
        }
    }
}
