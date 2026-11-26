import com.v2ray.ang.ui.kurdvpn.*

private class Engine(override val tag: String, var willStart: Boolean = true) : TunnelEngine {
    var started = false
    override fun prepare(): Boolean = true
    override fun start(): Boolean { started = willStart; return willStart }
    override fun stop() { started = false }
}
private class Router : SharedTunRouter {
    var started = false
    override fun install(mode: ProfilePolicy.Mode): Boolean { started = true; return true }
    override fun stop() { started = false }
}
fun main() {
    val x = Engine("xray")
    val d = Engine("masterdns")
    val r = Router()
    val c = DualEngineCoordinator(x, d, r)
    check(c.connect(ProfilePolicy.Mode.XRAY))
    check(x.started && !d.started && r.started)
    check(c.connect(ProfilePolicy.Mode.WHITE_DNS))
    check(!x.started && d.started && r.started)
    check(c.connect(ProfilePolicy.Mode.DUAL))
    check(x.started && d.started && r.started)
    d.willStart = false
    check(!c.connect(ProfilePolicy.Mode.DUAL))
    check(!x.started && !d.started && !r.started)
    check(c.state == DualEngineCoordinator.State.FAILED)
    println("PASS: independent/dual lifecycle and fail-closed rollback")
}
