/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Finds the devices on the Wi-Fi that announce themselves as [type], such as `_googlecast._tcp`, with
 * Android's own service discovery. Run it only while somebody is looking: [start] when the list opens,
 * [stop] when it closes.
 */
abstract class LanDiscovery<T : Any>(context: Context, private val type: String) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val _devices = MutableStateFlow<List<T>>(emptyList())
    val devices: StateFlow<List<T>> = _devices.asStateFlow()

    private var listener: NsdManager.DiscoveryListener? = null
    // Older Androids resolve one service at a time and fail a second request outright.
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val byServiceName = HashMap<String, T>()

    /** A device from its announcement, or null for one to leave out. */
    protected abstract fun read(serviceName: String, host: String, port: Int, attributes: Map<String, ByteArray?>): T?

    /** The list as it is shown. */
    protected abstract fun arrange(found: Collection<T>): List<T>

    @Synchronized
    fun start() {
        if (listener != null) return
        val nsd = nsd ?: return
        _devices.value = emptyList()
        byServiceName.clear()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { stop() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = enqueue(info)
            override fun onServiceLost(info: NsdServiceInfo) = lost(info.serviceName)
        }
        listener = l
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
    }

    @Synchronized
    fun stop() {
        val l = listener ?: return
        listener = null
        queue.clear()
        runCatching { nsd?.stopServiceDiscovery(l) }
    }

    @Synchronized
    private fun enqueue(info: NsdServiceInfo) {
        queue.addLast(info)
        resolveNext()
    }

    @Synchronized
    private fun resolveNext() {
        if (resolving || listener == null) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION") // The replacement needs API 34; this works on every version we support.
        runCatching {
            nsd?.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done()
                override fun onServiceResolved(info: NsdServiceInfo) {
                    found(info)
                    done()
                }
            })
        }.onFailure { done() }
    }

    @Synchronized
    private fun done() {
        resolving = false
        resolveNext()
    }

    @Synchronized
    private fun found(info: NsdServiceInfo) {
        @Suppress("DEPRECATION")
        val host = info.host?.hostAddress ?: return
        val device = read(info.serviceName.orEmpty(), host, info.port, info.attributes.orEmpty()) ?: return
        byServiceName[info.serviceName.orEmpty()] = device
        publish()
    }

    @Synchronized
    private fun lost(serviceName: String?) {
        if (byServiceName.remove(serviceName.orEmpty()) != null) publish()
    }

    private fun publish() {
        _devices.value = arrange(byServiceName.values)
    }
}

/**
 * Lets other devices on the Wi-Fi find something here with a [LanDiscovery], until it is closed. Where
 * Android can't do that, nobody finds it, and nothing else happens.
 */
class LanAnnouncement(context: Context, type: String, name: String, port: Int, attributes: Map<String, String>) : Closeable {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var listener: NsdManager.RegistrationListener? = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {}
        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) { listener = null }
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
    }

    init {
        val info = NsdServiceInfo().apply {
            // No more than 63 bytes go into the announcement.
            serviceName = generateSequence(name) { it.dropLast(1) }.first { it.toByteArray().size <= 63 }.trim()
            serviceType = type
            setPort(port)
            for ((key, value) in attributes) setAttribute(key, value)
        }
        runCatching { nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { listener = null }
    }

    override fun close() {
        val l = listener ?: return
        listener = null
        runCatching { nsd?.unregisterService(l) }
    }
}
