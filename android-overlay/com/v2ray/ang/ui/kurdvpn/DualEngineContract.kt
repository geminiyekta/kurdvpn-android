package com.v2ray.ang.ui.kurdvpn

/**
 * Safety-checked lifecycle contract for an eventual shared Android VpnService.
 * This is a tested coordinator, NOT a TUN packet router or shipped MasterDNS bridge.
 * The future adapters must implement native socket protection and a fail-closed router.
 */
internal interface TunnelEngine {
    val tag: String
    fun prepare(): Boolean
    fun start(): Boolean
    fun stop()
}

internal interface SharedTunRouter {
    /** True only when the TUN route is fully installed and both required outbounds are ready. */
    fun install(mode: ProfilePolicy.Mode): Boolean
    fun stop()
}

internal class DualEngineCoordinator(
    private val xray: TunnelEngine,
    private val dns: TunnelEngine,
    private val router: SharedTunRouter
) {
    enum class State { STOPPED, STARTING, CONNECTED_XRAY, CONNECTED_WHITE, CONNECTED_DUAL, FAILED }
    var state = State.STOPPED
        private set

    @Synchronized fun connect(mode: ProfilePolicy.Mode): Boolean {
        stop()
        state = State.STARTING
        val needX = mode != ProfilePolicy.Mode.WHITE_DNS
        val needD = mode != ProfilePolicy.Mode.XRAY
        val okay = try {
            (!needX || (xray.prepare() && xray.start())) &&
                (!needD || (dns.prepare() && dns.start())) &&
                router.install(mode)
        } catch (_: Exception) { false }
        if (!okay) {
            // No direct-connect fallback is permitted. Never advertise online state.
            router.stop(); xray.stop(); dns.stop()
            state = State.FAILED
            return false
        }
        state = when (mode) {
            ProfilePolicy.Mode.XRAY -> State.CONNECTED_XRAY
            ProfilePolicy.Mode.WHITE_DNS -> State.CONNECTED_WHITE
            ProfilePolicy.Mode.DUAL -> State.CONNECTED_DUAL
        }
        return true
    }

    @Synchronized fun stop() {
        router.stop(); xray.stop(); dns.stop()
        state = State.STOPPED
    }
}
