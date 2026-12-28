package com.tvbox.app.data

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress

/**
 * 优先返回 IPv4 地址，避免宽带 IPv6 TCP 不可达时先卡几十秒再回退；
 * 若目标仅有 IPv6 记录仍保留作为兜底。
 */
internal object Ipv4PreferredDns : Dns {
    @Volatile
    var enabled: Boolean = false

    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        if (!enabled || addresses.size <= 1) return addresses
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        if (ipv4.isEmpty() || ipv4.size == addresses.size) return addresses
        val others = addresses.filterNot { it is Inet4Address }
        return ipv4 + others
    }
}

internal fun OkHttpClient.Builder.preferIpv4(): OkHttpClient.Builder = dns(Ipv4PreferredDns)
