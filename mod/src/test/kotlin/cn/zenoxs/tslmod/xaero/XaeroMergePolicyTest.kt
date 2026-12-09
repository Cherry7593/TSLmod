package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.MergeDecision.DOWNLOAD_MISSING
import cn.zenoxs.tslmod.xaero.MergeDecision.KEEP_LOCAL
import cn.zenoxs.tslmod.xaero.MergeDecision.KEEP_LOCAL_NEWER
import cn.zenoxs.tslmod.xaero.MergeDecision.UPDATE_SYNCED
import cn.zenoxs.tslmod.xaero.MergeDecision.UPGRADE_OLDER_LOCAL
import cn.zenoxs.tslmod.xaero.MergeDecision.UP_TO_DATE
import cn.zenoxs.tslmod.xaero.MergeMode.MISSING_ONLY
import cn.zenoxs.tslmod.xaero.MergeMode.SMART
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class XaeroMergePolicyTest {
    private val remote = RemoteRegion(t = 1_000_000, s = 100)
    private val remoteMs = remote.mtimeMs

    private fun decide(local: LocalRegion?, record: SyncedRecord? = null, mode: MergeMode = SMART, overwrite: Boolean = true, r: RemoteRegion = remote) =
        XaeroMergePolicy.decide(mode, overwrite, local, record, r)

    @Test
    fun `mode ids`() {
        assertEquals(SMART, MergeMode.of("smart"))
        assertEquals(MISSING_ONLY, MergeMode.of("missing_only"))
        assertEquals(SMART, MergeMode.of("bogus"))
    }

    @Test
    fun `missing regions are always downloaded`() {
        assertEquals(DOWNLOAD_MISSING, decide(null))
        assertEquals(DOWNLOAD_MISSING, decide(null, mode = MISSING_ONLY))
        assertEquals(DOWNLOAD_MISSING, decide(null, overwrite = false))
    }

    @Test
    fun `missing_only never overwrites`() {
        assertEquals(KEEP_LOCAL, decide(LocalRegion(0, 1), mode = MISSING_ONLY))
        assertEquals(KEEP_LOCAL, decide(LocalRegion(remoteMs - 10 * 60_000, 1), SyncedRecord(1, remoteMs - 10 * 60_000, 1), mode = MISSING_ONLY))
    }

    @Test
    fun `untouched synced file updates only when server is newer`() {
        val synced = SyncedRecord(t = remote.t, mtimeMs = remoteMs, size = 100)
        assertEquals(UP_TO_DATE, decide(LocalRegion(remoteMs, 100), synced))
        val older = SyncedRecord(t = remote.t - 5, mtimeMs = (remote.t - 5) * 1000, size = 80)
        // 服务端仅比上次同步新 5 秒（宽限期内）也会更新，因为文件确认未被玩家改动
        assertEquals(UPDATE_SYNCED, decide(LocalRegion(older.mtimeMs, 80), older))
        assertEquals(UPDATE_SYNCED, decide(LocalRegion(older.mtimeMs, 80), older, overwrite = false))
    }

    @Test
    fun `player re-saved file is protected when not older than server`() {
        val synced = SyncedRecord(t = remote.t - 100, mtimeMs = (remote.t - 100) * 1000, size = 80)
        // Xaero 重新存盘：mtime 与大小都变了 → 视为玩家本地图
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs + 1, 95), synced))
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs, 95), synced))
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs + 1, 80)))
        // 只有大小变化也算玩家改动
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs, 81), SyncedRecord(remote.t, remoteMs, 80)))
    }

    @Test
    fun `older local file respects grace period and overwrite flag`() {
        val within = LocalRegion(remoteMs - XaeroMergePolicy.GRACE_MS, 10)
        assertEquals(KEEP_LOCAL, decide(within))
        val older = LocalRegion(remoteMs - XaeroMergePolicy.GRACE_MS - 1, 10)
        assertEquals(UPGRADE_OLDER_LOCAL, decide(older))
        assertEquals(KEEP_LOCAL, decide(older, overwrite = false))
    }
}
