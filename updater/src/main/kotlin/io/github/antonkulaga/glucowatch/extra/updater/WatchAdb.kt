package io.github.antonkulaga.glucowatch.extra.updater

import android.content.Context
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import java.security.Signature
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * This phone as an ADB client of the watch's Wireless debugging. Its key is made once and kept in the app's private
 * storage, so a watch that was paired once accepts the phone again without a new code (until the person revokes it
 * on the watch, or turns Wireless debugging off and on, which may forget it).
 */
internal class WatchAdb private constructor(private val key: PrivateKey, private val cert: Certificate) : AbsAdbConnectionManager() {
    init { api = android.os.Build.VERSION.SDK_INT }

    override fun getPrivateKey(): PrivateKey = key
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "GlucoPhone"

    companion object {
        /**
         * A fresh client with this phone's ADB key. Call disconnect(), never close(): close() destroys the key.
         * The key and its certificate live in one file, written whole or not at all and kept out of backups (a watch
         * trusts whoever holds it). One that does not match itself is replaced, and the watch then needs pairing again.
         */
        @Synchronized
        fun open(context: Context): WatchAdb {
            val dir = File(context.noBackupFilesDir, "watch-adb").apply { mkdirs() }
            val identity = File(dir, "identity.bin")
            read(identity)?.let { return it }
            // Before 0.1.33 the two halves were separate files under files/: taken over once, when they match.
            val old = File(context.filesDir, "watch-adb")
            val taken = runCatching { build(File(old, "key.pk8").readBytes(), File(old, "cert.der").readBytes()) }.getOrNull()
            val (key, cert) = taken?.let { File(old, "key.pk8").readBytes() to File(old, "cert.der").readBytes() } ?: generate()
            val temp = File(dir, "identity.tmp")
            java.io.DataOutputStream(temp.outputStream()).use { out ->
                out.writeInt(key.size); out.write(key); out.writeInt(cert.size); out.write(cert); out.flush()
            }
            if (!temp.renameTo(identity)) { temp.copyTo(identity, overwrite = true); temp.delete() }
            old.deleteRecursively()
            return read(identity) ?: error("This phone's key for the watch could not be kept")
        }

        /** Forgets this phone's key: the watch must be paired again with a new code. */
        @Synchronized
        fun forget(context: Context) {
            File(context.noBackupFilesDir, "watch-adb").deleteRecursively(); File(context.filesDir, "watch-adb").deleteRecursively()
        }

        private fun read(identity: File): WatchAdb? = runCatching {
            java.io.DataInputStream(identity.inputStream()).use { input ->
                val key = ByteArray(input.readInt().also { require(it in 1..16_384) }).also(input::readFully)
                val cert = ByteArray(input.readInt().also { require(it in 1..16_384) }).also(input::readFully)
                build(key, cert)
            }
        }.getOrNull()

        /** The client for a key and a certificate that belong together; anything else throws. */
        private fun build(key: ByteArray, cert: ByteArray): WatchAdb {
            val private = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)) as java.security.interfaces.RSAPrivateKey
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream())
            require((certificate.publicKey as java.security.interfaces.RSAPublicKey).modulus == private.modulus) { "The key and its certificate do not match" }
            return WatchAdb(private, certificate)
        }

        private fun generate(): Pair<ByteArray, ByteArray> {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            // A self-signed certificate, which is all ADB asks of a client: built with bcprov alone.
            val name = X500Name("CN=GlucoPhone")
            val now = System.currentTimeMillis()
            val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
            val tbs = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(now)); setSignature(algorithm); setIssuer(name); setSubject(name)
                setStartDate(Time(Date(now - 86_400_000L))); setEndDate(Time(Date(now + 30L * 365 * 86_400_000L)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(tbs.encoded); sign() }
            val der = DERSequence(ASN1EncodableVector().apply { add(tbs); add(algorithm); add(DERBitString(signature)) }).encoded
            return pair.private.encoded to der
        }
    }
}
