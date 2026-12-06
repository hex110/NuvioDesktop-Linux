package com.nuvio.app.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * Sockets that refuse to connect to an address third-party code has no business reaching: this PC
 * (loopback), link-local (169.254.0.0/16 and fe80::/10, which hold cloud metadata endpoints), the
 * unspecified address and multicast.
 *
 * The check runs on the address actually being connected to, so it holds for a URL written as an
 * IP (OkHttp resolves those without asking its `Dns`), for every hop of a redirect, and for a DNS
 * name that answers with a public address once and a loopback one the next time.
 *
 * Private LAN addresses (192.168.x.x and the like) are left alone: plugins that talk to a
 * self-hosted indexer on the home network keep working.
 */
internal object PublicNetworkSocketFactory : SocketFactory() {
    override fun createSocket(): Socket = PublicNetworkSocket()

    override fun createSocket(host: String, port: Int): Socket =
        PublicNetworkSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        PublicNetworkSocket().apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        PublicNetworkSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        PublicNetworkSocket().apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }
}

/** Whether a connection to [address] is refused by [PublicNetworkSocketFactory]. */
internal fun isNonPublicNetworkTarget(address: InetAddress): Boolean =
    address.isLoopbackAddress ||
        address.isLinkLocalAddress ||
        address.isAnyLocalAddress ||
        address.isMulticastAddress

private class PublicNetworkSocket : Socket() {
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val address = (endpoint as? InetSocketAddress)?.address
            ?: throw IOException("refused: unresolved address")
        if (isNonPublicNetworkTarget(address)) {
            throw IOException("refused: ${address.hostAddress} is not a public network address")
        }
        super.connect(endpoint, timeout)
    }
}
