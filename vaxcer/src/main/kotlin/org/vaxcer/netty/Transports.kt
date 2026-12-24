package org.vaxcer.netty

import io.netty.channel.IoHandlerFactory
import io.netty.channel.ServerChannel
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.DatagramChannel
import io.netty.channel.socket.nio.NioDatagramChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import org.vaxcer.web.server.Transport
import org.slf4j.LoggerFactory

/** The selected transport. Loads native classes only when their transport is selected. */
internal class SelectedTransport(
    val transport: Transport,
    val ioHandlerFactory: () -> IoHandlerFactory,
    val serverChannel: Class<out ServerChannel>,
    val datagramChannel: Class<out DatagramChannel>,
)

internal object Transports {
    private val log = LoggerFactory.getLogger(Transports::class.java)

    private val inNativeImage: Boolean get() = System.getProperty("org.graalvm.nativeimage.imagecode") != null

    fun select(requested: Transport): SelectedTransport = when (requested) {
        Transport.NIO -> nio()
        // Native images extract native libraries to temporary files on each launch, adding to startup time.
        // Use NIO for AUTO in native images. Load epoll or kqueue only when explicitly selected.
        Transport.AUTO -> if (inNativeImage) nio() else (probe(Transport.EPOLL) ?: probe(Transport.KQUEUE))?.let { load(it) } ?: nio()
        else -> {
            val reason = unavailableReason(requested)
            if (reason != null) {
                throw IllegalStateException(
                    "Transport vaxcer.server.transport=${requested.name.lowercase()} is unavailable: $reason. ${hint(requested)}",
                )
            }
            load(requested)
        }
    }

    private fun nio() = SelectedTransport(
        Transport.NIO, { NioIoHandler.newFactory() }, NioServerSocketChannel::class.java, NioDatagramChannel::class.java,
    )

    /** Returns [transport] if available, or null otherwise. */
    private fun probe(transport: Transport): Transport? {
        val reason = unavailableReason(transport) ?: return transport
        log.debug("Skipping {} transport: {}", transport, reason)
        return null
    }

    private fun unavailableReason(transport: Transport): String? {
        val (marker, check) = when (transport) {
            Transport.EPOLL -> "io.netty.channel.epoll.Epoll" to { Native.epoll() }
            Transport.KQUEUE -> "io.netty.channel.kqueue.KQueue" to { Native.kqueue() }
            Transport.IO_URING -> "io.netty.channel.uring.IoUring" to { Native.ioUring() }
            Transport.NIO, Transport.AUTO -> return null
        }
        if (!isPresent(marker)) return "Netty native transport classes are missing from the classpath"
        return try {
            check()
        } catch (e: LinkageError) {
            "Failed to load the native library (${e.message})"
        }
    }

    private fun load(transport: Transport): SelectedTransport = when (transport) {
        Transport.EPOLL -> Native.epollTransport()
        Transport.KQUEUE -> Native.kqueueTransport()
        Transport.IO_URING -> Native.ioUringTransport()
        Transport.NIO, Transport.AUTO -> nio()
    }

    private fun hint(transport: Transport): String = when (transport) {
        Transport.EPOLL -> "On Linux, add io.netty:netty-transport-native-epoll:<version>:linux-x86_64 (or linux-aarch_64)"
        Transport.KQUEUE -> "On macOS, add io.netty:netty-transport-native-kqueue:<version>:osx-aarch_64 (or osx-x86_64)"
        Transport.IO_URING -> "On Linux 5.x or later, add io.netty:netty-transport-native-io_uring:<version>:linux-x86_64"
        else -> ""
    }

    private fun isPresent(name: String): Boolean = try {
        Class.forName(name, false, Transports::class.java.classLoader)
        true
    } catch (_: ClassNotFoundException) {
        false
    } catch (_: LinkageError) {
        false
    }

    /** Access native classes only after checking that they are present. */
    private object Native {
        fun epoll(): String? = if (io.netty.channel.epoll.Epoll.isAvailable()) null else causeOf(io.netty.channel.epoll.Epoll.unavailabilityCause())
        fun kqueue(): String? = if (io.netty.channel.kqueue.KQueue.isAvailable()) null else causeOf(io.netty.channel.kqueue.KQueue.unavailabilityCause())
        fun ioUring(): String? = if (io.netty.channel.uring.IoUring.isAvailable()) null else causeOf(io.netty.channel.uring.IoUring.unavailabilityCause())

        fun epollTransport() = SelectedTransport(
            Transport.EPOLL, { io.netty.channel.epoll.EpollIoHandler.newFactory() }, io.netty.channel.epoll.EpollServerSocketChannel::class.java,
            io.netty.channel.epoll.EpollDatagramChannel::class.java,
        )

        fun kqueueTransport() = SelectedTransport(
            Transport.KQUEUE, { io.netty.channel.kqueue.KQueueIoHandler.newFactory() }, io.netty.channel.kqueue.KQueueServerSocketChannel::class.java,
            io.netty.channel.kqueue.KQueueDatagramChannel::class.java,
        )

        fun ioUringTransport() = SelectedTransport(
            Transport.IO_URING, { io.netty.channel.uring.IoUringIoHandler.newFactory() }, io.netty.channel.uring.IoUringServerSocketChannel::class.java,
            io.netty.channel.uring.IoUringDatagramChannel::class.java,
        )

        private fun causeOf(e: Throwable?): String = e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "unknown reason"
    }
}
