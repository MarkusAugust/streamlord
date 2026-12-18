package no.sobernetics.streamlord.intellij

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Servers on the loopback that fail, or answer, as a crashed, busy, misconfigured or ordinary server does, closed with the test. */
internal class FailingServers : AutoCloseable {
    private val held = CopyOnWriteArrayList<Closeable>()
    val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

    /** A port on [address] whose every connection [handle] serves on a thread of its own, the socket closed after. */
    fun serve(
        address: InetAddress = loopback,
        handle: (Socket) -> Unit,
    ): Int {
        val server = ServerSocket(0, 50, address).also { held += it }
        Thread {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                held += socket
                Thread { runCatching { socket.use(handle) } }.apply {
                    isDaemon = true
                    start()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return server.localPort
    }

    fun hold(closeable: Closeable) {
        held += closeable
    }

    override fun close() = held.forEach { runCatching { it.close() } }
}
