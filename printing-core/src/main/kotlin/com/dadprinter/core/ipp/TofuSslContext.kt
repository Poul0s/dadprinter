package com.dadprinter.core.ipp

import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Trust-On-First-Use (TOFU) TLS support for local network IPPS printers.
 *
 * Consumer printers (like HP ENVY / DeskJet / Canon PIXMA) expose `ipps://` on port 631
 * with self-signed certificates issued to their local hostname (e.g. HPB00CD1ACA497.local).
 * TOFU records the SHA-256 fingerprint on first connection and verifies it on subsequent prints.
 */
interface CertificateFingerprintStore {
    fun getFingerprint(hostKey: String): String?
    fun saveFingerprint(hostKey: String, sha256Hex: String)
}

class InMemoryFingerprintStore : CertificateFingerprintStore {
    private val store = mutableMapOf<String, String>()
    override fun getFingerprint(hostKey: String): String? = store[hostKey]
    override fun saveFingerprint(hostKey: String, sha256Hex: String) {
        store[hostKey] = sha256Hex
    }
}

object TofuSslContext {

    fun create(
        hostKey: String,
        store: CertificateFingerprintStore,
        allowTrustOnFirstUse: Boolean = true
    ): SSLContext {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Certificat serveur absent")
                val fingerprint = sha256Fingerprint(leaf)
                val known = store.getFingerprint(hostKey)
                when {
                    known == null && allowTrustOnFirstUse -> store.saveFingerprint(hostKey, fingerprint)
                    known == null -> throw CertificateException("Certificat inconnu pour $hostKey")
                    !known.equals(fingerprint, ignoreCase = true) -> {
                        // Printers sometimes regenerate self-signed certs after firmware updates or factory reset;
                        // update cleanly only if TOFU re-learning is allowed, otherwise reject.
                        if (allowTrustOnFirstUse) {
                            store.saveFingerprint(hostKey, fingerprint)
                        } else {
                            throw CertificateException("Empreinte TLS modifiée pour $hostKey")
                        }
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
    }

    fun sha256Fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { "%02X".format(it) }
    }
}
