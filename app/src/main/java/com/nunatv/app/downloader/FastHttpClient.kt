package com.nunatv.app.downloader

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp client modeled after ym-port's ipv4_client:
 * - Pins DNS resolution to IPv4 first so InnerTube /player calls and googlevideo
 *   media fetches leave from the same egress IP family (avoids IP-mismatch 403s).
 * - Forces HTTP/1.1 because some googlevideo edges reject h2 fetches on Android.
 * - Reuses a single connection pool across resolve, probe, download, and playback.
 */
object FastHttpClient {

    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            val v6 = all.filterNot { it is Inet4Address }
            // Put IPv4 ahead of IPv6 so InnerTube & googlevideo stay on the same
            // egress family when IPv4 works, while still functioning on IPv6-only/NAT64 networks.
            return if (v4.isNotEmpty()) v4 + v6 else all
        }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ipv4FirstDns)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Short-timeout client sharing the same connection pool & DNS for InnerTube API calls. */
    val fastApiClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    /** Long-timeout client for the music.youtube.com homepage fetch that yields visitorData. */
    val visitorClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** Ultra-short client sharing the same pool for 1-byte stream accessibility probes. */
    val probeClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Client pemutaran stream progresif. Read timeout sengaja jauh lebih longgar
     * daripada client API: satu chunk range 2 MB di jaringan TV yang lambat bisa
     * butuh puluhan detik, dan timeout di tengah chunk memaksa sambung ulang
     * (atau menggagalkan pemutaran) padahal koneksinya masih sehat.
     */
    val streamClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
}
