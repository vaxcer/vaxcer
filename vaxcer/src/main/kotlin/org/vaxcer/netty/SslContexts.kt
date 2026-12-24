package org.vaxcer.netty

import io.netty.handler.codec.http2.Http2SecurityUtil
import io.netty.handler.ssl.ApplicationProtocolConfig
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslProvider
import io.netty.handler.ssl.SupportedCipherSuiteFilter
import org.vaxcer.web.server.SslConfig
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory

internal object SslContexts {
    fun keyManagerFactory(config: SslConfig): KeyManagerFactory {
        val password = config.keyStorePassword?.toCharArray()
        val store = KeyStore.getInstance(config.keyStoreType)
        Files.newInputStream(config.keyStore!!).use { store.load(it, password) }
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
    }

    /** Builds a server context from PEM files or a key store. With [http2], it offers h2 and http/1.1 through ALPN. */
    fun create(config: SslConfig, http2: Boolean): SslContext {
        val builder = if (config.keyStore != null) {
            SslContextBuilder.forServer(keyManagerFactory(config))
        } else {
            SslContextBuilder.forServer(config.certificateChain!!.toFile(), config.privateKey!!.toFile(), config.privateKeyPassword)
        }
        builder.sslProvider(SslProvider.JDK).protocols(config.protocols)
        if (http2) {
            builder.ciphers(Http2SecurityUtil.CIPHERS, SupportedCipherSuiteFilter.INSTANCE)
                .applicationProtocolConfig(
                    ApplicationProtocolConfig(
                        ApplicationProtocolConfig.Protocol.ALPN,
                        ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
                        ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
                        ApplicationProtocolNames.HTTP_2,
                        ApplicationProtocolNames.HTTP_1_1,
                    ),
                )
        }
        return try {
            builder.build()
        } catch (e: Exception) {
            throw IllegalStateException("Could not load the SSL certificate or key: ${e.message}", e)
        }
    }
}
