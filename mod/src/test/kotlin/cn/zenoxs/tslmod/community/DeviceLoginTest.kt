package cn.zenoxs.tslmod.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceLoginTest {
    private var now = 1_000_000L
    private val login = DeviceLogin { now }
    private val code = DeviceCode(Secret("device-secret"), "F7EA-VH2R", "https://zenoxs.cn/mod/link?code=F7EA-VH2R", 600, 5)
    private val user = Author("1024", "喵喵", null, "Steve")

    private fun started(): Int {
        val gen = login.begin()!!
        login.onDeviceCode(gen, ApiResult.Ok(code))
        return gen
    }

    private fun waiting() = login.state as DeviceLogin.State.Waiting

    @Test
    fun `waits one interval before the first poll and never overlaps polls`() {
        val gen = started()
        assertEquals("F7EA-VH2R", waiting().userCode)
        assertNull(login.pollDue())
        now += 4_999
        assertNull(login.pollDue())
        now += 1
        assertEquals(Secret("device-secret"), login.pollDue())
        assertNull(login.pollDue(), "上一个轮询还在途")
        login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(5)))
        assertNull(login.pollDue())
        now += 5_000
        assertNotNull(login.pollDue())
        assertFalse(login.state.toString().contains("device-secret"))
    }

    @Test
    fun `pending then ok yields success with token`() {
        val gen = started()
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(5)))
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Ok(TokenPoll.Ok(Secret("tslmod_token"), user)))
        val success = login.state as DeviceLogin.State.Success
        assertEquals("tslmod_token", success.token.value)
        assertEquals(user, success.user)
        assertNull(login.pollDue())
        assertFalse(login.active)
    }

    @Test
    fun `slow down stretches the interval`() {
        val gen = started()
        now += 5_000; login.pollDue()
        login.onPoll(gen, ApiResult.Ok(TokenPoll.SlowDown(5)))
        assertEquals(5_000 + DeviceLogin.SLOW_DOWN_STEP_MS, waiting().intervalMs)
        now += 5_000
        assertNull(login.pollDue(), "放慢后不能按原间隔轮询")
        now += DeviceLogin.SLOW_DOWN_STEP_MS
        assertNotNull(login.pollDue())
        // 之后的 pending 不会把间隔改回更快
        login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(5)))
        assertEquals(5_000 + DeviceLogin.SLOW_DOWN_STEP_MS, waiting().intervalMs)
        // 限频也按放慢处理
        now += waiting().intervalMs; login.pollDue()
        login.onPoll(gen, ApiResult.Failure(429, "rate_limited", "操作太快了，歇一会儿再试。"))
        assertEquals(5_000 + 2 * DeviceLogin.SLOW_DOWN_STEP_MS, waiting().intervalMs)
    }

    @Test
    fun `server intervals longer than a minute are honored`() {
        val gen = started()
        now += 5_000; login.pollDue()
        login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(90)))
        assertEquals(90_000, waiting().intervalMs)
        now += 60_000
        assertNull(login.pollDue())
        now += 30_000
        assertNotNull(login.pollDue())
        login.onPoll(gen, ApiResult.Ok(TokenPoll.SlowDown(90)))
        assertTrue(waiting().intervalMs >= 90_000)
        // 超过十分钟的间隔也不缩短
        login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(900)))
        assertEquals(900_000, waiting().intervalMs)
    }

    @Test
    fun `denied and expired stop polling`() {
        var gen = started()
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Ok(TokenPoll.Denied))
        assertEquals(DeviceLogin.State.Denied, login.state)
        now += 60_000
        assertNull(login.pollDue())

        gen = started()
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Ok(TokenPoll.Expired))
        assertEquals(DeviceLogin.State.Expired, login.state)
        assertNull(login.pollDue())
    }

    @Test
    fun `local expiry timer stops polling without contacting the server`() {
        val gen = started()
        var polls = 0
        repeat(200) {
            now += 5_000
            if (login.pollDue() != null) { polls++; login.onPoll(gen, ApiResult.Ok(TokenPoll.Pending(5))) }
        }
        assertEquals(DeviceLogin.State.Expired, login.state)
        assertTrue(polls in 118..120, "600 秒内按 5 秒间隔约轮询 119 次，实际 $polls")
        // 在途时过期：迟到的 pending 也直接判过期
        val gen2 = started()
        now += 595_000
        assertNotNull(login.pollDue())
        now += 10_000
        login.onPoll(gen2, ApiResult.Ok(TokenPoll.Pending(5)))
        assertEquals(DeviceLogin.State.Expired, login.state)
    }

    @Test
    fun `network and server errors keep waiting, other client errors fail`() {
        val gen = started()
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.NetworkError(true, "HttpTimeoutException"))
        assertTrue(login.state is DeviceLogin.State.Waiting)
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Failure(503, "feature_unavailable", "维护中"))
        assertTrue(login.state is DeviceLogin.State.Waiting)
        now += 5_000; login.pollDue(); login.onPoll(gen, ApiResult.Failure(400, "validation_error", "缺少 deviceCode"))
        assertTrue(login.state is DeviceLogin.State.Failed)
    }

    @Test
    fun `device code request failure can be retried`() {
        val gen = login.begin()!!
        assertNull(login.begin(), "进行中不能重复开始")
        login.onDeviceCode(gen, ApiResult.NetworkError(false, "ConnectException"))
        val failed = login.state as DeviceLogin.State.Failed
        assertEquals(UiText.key(CommunityText.ERROR_NETWORK), CommunityText.error(failed.error))
        assertNotNull(login.begin())
    }

    @Test
    fun `cancel and restart drop late results from the previous generation`() {
        val old = started()
        now += 5_000
        assertNotNull(login.pollDue())
        login.cancel()
        assertEquals(DeviceLogin.State.Idle, login.state)
        login.onPoll(old, ApiResult.Ok(TokenPoll.Ok(Secret("tslmod_late"), user)))
        assertEquals(DeviceLogin.State.Idle, login.state, "取消后迟到的令牌不能生效")

        val fresh = login.begin()!!
        login.onDeviceCode(old, ApiResult.Ok(code))
        assertEquals(DeviceLogin.State.Requesting, login.state)
        login.onDeviceCode(fresh, ApiResult.Ok(code.copy(userCode = "ABCD-EFGH")))
        assertEquals("ABCD-EFGH", waiting().userCode)
    }
}
