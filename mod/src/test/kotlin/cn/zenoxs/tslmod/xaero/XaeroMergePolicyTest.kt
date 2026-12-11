package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.MergeDecision.DOWNLOAD_MISSING
import cn.zenoxs.tslmod.xaero.MergeDecision.KEEP_LOCAL
import cn.zenoxs.tslmod.xaero.MergeDecision.KEEP_LOCAL_NEWER
import cn.zenoxs.tslmod.xaero.MergeDecision.MERGE_MISSING_CHUNKS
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
    fun `missing_only only fills missing chunks when remote version not yet merged`() {
        assertEquals(MERGE_MISSING_CHUNKS, decide(LocalRegion(0, 1), mode = MISSING_ONLY))
        assertEquals(MERGE_MISSING_CHUNKS, decide(LocalRegion(remoteMs - 10 * 60_000, 1), SyncedRecord(1, remoteMs - 10 * 60_000, 1), mode = MISSING_ONLY))
        assertEquals(KEEP_LOCAL, decide(LocalRegion(remoteMs + 1, 95), SyncedRecord(remote.t, remoteMs, 80), mode = MISSING_ONLY))
        assertEquals(UP_TO_DATE, decide(LocalRegion(remoteMs, 80), SyncedRecord(remote.t, remoteMs, 80), mode = MISSING_ONLY))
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
    fun `player re-saved file merges missing chunks once per remote version then keeps local`() {
        val olderRecord = SyncedRecord(t = remote.t - 100, mtimeMs = (remote.t - 100) * 1000, size = 80)
        // 尚未合并过当前服务端版本：进入区块级补缺，不覆盖玩家已探索区块
        assertEquals(MERGE_MISSING_CHUNKS, decide(LocalRegion(remoteMs + 1, 95), olderRecord))
        assertEquals(MERGE_MISSING_CHUNKS, decide(LocalRegion(remoteMs, 95), olderRecord))
        assertEquals(MERGE_MISSING_CHUNKS, decide(LocalRegion(remoteMs + 1, 80)))
        // 已合并过当前服务端版本（record.t >= remote.t），即便 Xaero 又重新存盘也直接保留本地，不重复拉取
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs + 5000, 95), SyncedRecord(remote.t, remoteMs, 80)))
        assertEquals(KEEP_LOCAL_NEWER, decide(LocalRegion(remoteMs, 81), SyncedRecord(remote.t, remoteMs, 80)))
    }

    @Test
    fun `older local file respects grace period and overwrite flag`() {
        val within = LocalRegion(remoteMs - XaeroMergePolicy.GRACE_MS, 10)
        assertEquals(MERGE_MISSING_CHUNKS, decide(within))
        assertEquals(KEEP_LOCAL, decide(within, SyncedRecord(remote.t, remoteMs, 99)))
        val older = LocalRegion(remoteMs - XaeroMergePolicy.GRACE_MS - 1, 10)
        assertEquals(UPGRADE_OLDER_LOCAL, decide(older))
        assertEquals(MERGE_MISSING_CHUNKS, decide(older, overwrite = false))
        assertEquals(KEEP_LOCAL, decide(older, SyncedRecord(remote.t, remoteMs, 99), overwrite = false))
    }
}
