package com.vexora.gtasatrainer

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/** Клиент к libgtatrainer.so внутри процесса игры (127.0.0.1:38211). */
object TrainerClient {
    private const val PORT = 38211
    private val io = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null

    @Volatile var connected = false
    @Volatile var hooked = false

    private fun ensure(): Socket? {
        socket?.let { if (it.isConnected && !it.isClosed) return it }
        return try {
            Socket().also {
                it.tcpNoDelay = true
                it.soTimeout = 1500
                it.connect(InetSocketAddress("127.0.0.1", PORT), 700)
                socket = it
            }
        } catch (e: Exception) { socket = null; connected = false; null }
    }

    private fun readLine(ins: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = ins.read()
            if (c < 0 || c == '\n'.code) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** Отправка команды без ожидания ответа в UI-потоке. */
    fun send(cmd: String) {
        io.execute {
            val s = ensure() ?: return@execute
            try {
                s.getOutputStream().apply { write((cmd + "\n").toByteArray()); flush() }
                if (!cmd.startsWith("hold")) readLine(s.getInputStream())
            } catch (e: Exception) {
                try { s.close() } catch (_: Exception) {}
                socket = null; connected = false
            }
        }
    }

    /** Проверка связи; onResult вызывается в фоновом потоке. */
    fun ping(onResult: (connected: Boolean, hooked: Boolean) -> Unit) {
        io.execute {
            val s = ensure()
            if (s == null) { connected = false; hooked = false; onResult(false, false); return@execute }
            try {
                s.getOutputStream().apply { write("ping\n".toByteArray()); flush() }
                val r = readLine(s.getInputStream())
                connected = r.startsWith("PONG")
                hooked = r.contains("hooked=1")
            } catch (e: Exception) {
                try { s.close() } catch (_: Exception) {}
                socket = null; connected = false; hooked = false
            }
            onResult(connected, hooked)
        }
    }
}
