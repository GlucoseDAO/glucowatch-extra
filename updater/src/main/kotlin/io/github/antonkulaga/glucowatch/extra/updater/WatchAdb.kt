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
import java.math.BigInteger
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
        /** A fresh client with this phone's ADB key. Call disconnect(), never close(): close() destroys the key. */
        fun open(context: Context): WatchAdb {
            val dir = File(context.filesDir, "watch-adb").apply { mkdirs() }
            val keyFile = File(dir, "key.pk8"); val certFile = File(dir, "cert.der")
            if (!keyFile.isFile || !certFile.isFile) {
                val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
                val pair = generator.generateKeyPair()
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
                val signed = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
                certFile.writeBytes(signed.encoded)
                keyFile.writeBytes(pair.private.encoded)
            }
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            return WatchAdb(key, cert)
        }
    }
}
