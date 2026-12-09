package cn.zenoxs.tslmod.xaero

enum class MergeMode(val id: String) {
    SMART("smart"), MISSING_ONLY("missing_only");

    companion object {
        /** 未知取值按默认 `smart` 处理。 */
        fun of(id: String): MergeMode = entries.firstOrNull { it.id == id } ?: SMART
    }
}

/** 本地 `<rx>_<rz>.zip` 的现状。 */
data class LocalRegion(val mtimeMs: Long, val size: Long)

/** 本同步器上次写入该区域时记下的来源版本与写盘后的文件指纹。 */
data class SyncedRecord(val t: Long, val mtimeMs: Long, val size: Long)

enum class MergeDecision(val download: Boolean) {
    /** 本地没有该区域，补全。 */
    DOWNLOAD_MISSING(true),
    /** 本地文件由同步器写入且未被玩家改动，服务端有更新版本。 */
    UPDATE_SYNCED(true),
    /** 本地文件明显早于服务端（超过宽限期），按设置升级。 */
    UPGRADE_OLDER_LOCAL(true),
    /** 本地已是同步器写入的同一版本。 */
    UP_TO_DATE(false),
    /** 本地由玩家探索生成，且不早于服务端：保留玩家新图。 */
    KEEP_LOCAL_NEWER(false),
    /** 其他保留本地的情况（`missing_only`、宽限期内、或关闭了升级旧图）。 */
    KEEP_LOCAL(false),
}

object XaeroMergePolicy {
    /** 本地文件早于服务端超过该时长才视为“明显更旧”。 */
    const val GRACE_MS = 60_000L

    fun decide(
        mode: MergeMode,
        overwriteOlderLocal: Boolean,
        local: LocalRegion?,
        record: SyncedRecord?,
        remote: RemoteRegion,
    ): MergeDecision {
        if (local == null) return MergeDecision.DOWNLOAD_MISSING
        if (mode == MergeMode.MISSING_ONLY) return MergeDecision.KEEP_LOCAL
        val untouchedSinceSync = record != null && record.mtimeMs == local.mtimeMs && record.size == local.size
        if (untouchedSinceSync) {
            return if (remote.t > record.t) MergeDecision.UPDATE_SYNCED else MergeDecision.UP_TO_DATE
        }
        val remoteMs = remote.mtimeMs
        if (local.mtimeMs >= remoteMs) return MergeDecision.KEEP_LOCAL_NEWER
        if (local.mtimeMs + GRACE_MS < remoteMs) {
            return if (overwriteOlderLocal) MergeDecision.UPGRADE_OLDER_LOCAL else MergeDecision.KEEP_LOCAL
        }
        return MergeDecision.KEEP_LOCAL
    }
}
