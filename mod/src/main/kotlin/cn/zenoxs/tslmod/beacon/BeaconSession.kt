package cn.zenoxs.tslmod.beacon

import cn.zenoxs.tslmod.chat.SendBudget

/**
 * `tsl:beacon_ui` 的连接归属：只在服务端用 REGISTER 宣告频道后（`hello` 真正发出）才接收/发送，
 * 绝不向其他服务器盲发探测包。断线、UNREGISTER 时由调用方清理界面与预览。
 */
class BeaconSession<C : Any> {
    private var owner: C? = null
    private var advertised = false
    var greeted = false
        private set
    /** 服务端回 `hello_ack` 的协议版本；null 表示尚未确认。 */
    var protocolVersion: Int? = null
        private set
    var budget = SendBudget()
        private set

    fun join(connection: C, hello: () -> Boolean) {
        reset(connection)
        register(connection, hello)
    }

    /** `hello` 由调用方在 `canSend` 为真时才真正发出；返回 false 表示服务端尚未宣告频道。 */
    fun register(connection: C, hello: () -> Boolean) {
        if (owner !== connection) return
        advertised = true
        if (!greeted) greeted = hello()
    }

    fun unregister(connection: C): Boolean {
        if (owner !== connection) return false
        val wasActive = advertised && greeted
        advertised = false
        greeted = false
        protocolVersion = null
        return wasActive
    }

    fun acknowledge(version: Int) { protocolVersion = version }

    /** 每个包都严格校验 `"v":1`，这里不再以 `hello_ack` 的版本号拦截。 */
    fun receivingFrom(connection: C?) = connection != null && connection === owner && advertised && greeted

    fun disconnect(connection: C): Boolean {
        if (owner !== connection) return false
        reset(null)
        return true
    }

    private fun reset(next: C?) {
        owner = next
        advertised = false
        greeted = false
        protocolVersion = null
        budget = SendBudget()
    }
}
