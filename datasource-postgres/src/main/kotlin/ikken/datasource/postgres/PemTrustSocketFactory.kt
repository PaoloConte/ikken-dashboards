package ikken.datasource.postgres

import org.postgresql.ssl.WrappedFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * Trusts only the CA certificates of [pem] (`verify: custom_ca`). pgjdbc instantiates it by name and passes the
 * `sslfactoryarg` connection property; its own `sslrootcert` accepts a file path only.
 */
class PemTrustSocketFactory(pem: String) : WrappedFactory() {
    init {
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream())
            .forEachIndexed { index, certificate -> trusted.setCertificateEntry("ca-$index", certificate) }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trusted) }.trustManagers
        factory = SSLContext.getInstance("TLS").apply { init(null, trustManagers, null) }.socketFactory
    }
}
