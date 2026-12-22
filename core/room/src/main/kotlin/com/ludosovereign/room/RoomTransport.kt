package com.ludosovereign.room

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * One connection to a relay. Provider-agnostic: anything that can carry text messages both ways
 * (this WebSocket relay, Firebase, a LAN socket) can implement it.
 */
interface RoomTransport {
    /** Messages from the relay. Closes (with or without a cause) when the connection ends. */
    val incoming: ReceiveChannel<String>
    /** Starts connecting; messages sent before the connection is up are queued. */
    fun open()
    /** False when the connection is gone or its outgoing buffer is full. */
    fun send(text: String): Boolean
    /** Flushes queued messages, then closes. Safe to call more than once. */
    fun close()
}

fun interface RoomTransportFactory { fun create(url: String): RoomTransport }

/** WebSocket transport; OkHttp does all socket work on its own small, bounded pool. */
class WebSocketTransportFactory : RoomTransportFactory {
    // Built on the first room join: offline players never pay for it.
    private val client by lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequests = 4; maxRequestsPerHost = 4 })
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS) // the handshake only; pings watch the open socket
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(8, TimeUnit.SECONDS)
            .build()
    }

    override fun create(url: String): RoomTransport = WebSocketTransport(client, url)
}

private class WebSocketTransport(private val client: OkHttpClient, private val url: String) : RoomTransport {
    private val inbox = Channel<String>(capacity = 512)
    override val incoming: ReceiveChannel<String> = inbox
    @Volatile private var socket: WebSocket? = null

    override fun open() {
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                // A reader this far behind cannot catch up; drop the link and resync on reconnect.
                if (inbox.trySend(text).isFailure) webSocket.cancel()
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); inbox.close() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.close(t) }
        })
    }

    override fun send(text: String): Boolean = socket?.send(text) ?: false
    override fun close() { if (socket?.close(1000, null) != true) socket?.cancel(); inbox.close() }
}
