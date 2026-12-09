package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.XaeroJson.long
import com.google.gson.JsonObject
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * 每个 Xaero 缓存目录下的轻量元数据 `.tsl-xaero-sync.json`：记录同步器写入过的区域版本与写盘指纹，
 * 供 `smart` 合并区分“同步器写的旧版本”和“玩家本地重新生成的新图”。键为 `<serverId>/<dim>/<rx>_<rz>`。
 * 损坏或缺失时视为空记录，绝不因此报错。
 */
class XaeroSyncMetadata private constructor(private val records: MutableMap<String, SyncedRecord>) {
    @Synchronized
    fun get(serverId: String, dim: String, pos: RegionPos): SyncedRecord? = records[key(serverId, dim, pos)]

    @Synchronized
    fun put(serverId: String, dim: String, pos: RegionPos, record: SyncedRecord) {
        records[key(serverId, dim, pos)] = record
    }

    @get:Synchronized
    val size get() = records.size

    @Synchronized
    fun save(folder: Path) {
        val regions = JsonObject()
        records.toSortedMap().forEach { (k, r) ->
            regions.add(k, JsonObject().apply { addProperty("t", r.t); addProperty("m", r.mtimeMs); addProperty("s", r.size) })
        }
        val root = JsonObject().apply { addProperty("v", 1); add("regions", regions) }
        Files.createDirectories(folder)
        val temp = Files.createTempFile(folder, ".tsl-xaero-sync-", ".tmp")
        try {
            Files.writeString(temp, root.toString() + "\n")
            try {
                Files.move(temp, folder.resolve(FILE_NAME), REPLACE_EXISTING, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, folder.resolve(FILE_NAME), REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        const val FILE_NAME = ".tsl-xaero-sync.json"
        /** 约 20 万条记录；超过时宁可放弃旧指纹也不把超大文件读进内存。 */
        private const val MAX_BYTES = 16 * 1024 * 1024
        private val keyPattern = Regex("^[a-z0-9_-]{1,32}/[a-z0-9_-]{1,32}/-?\\d{1,7}_-?\\d{1,7}$")

        fun key(serverId: String, dim: String, pos: RegionPos) = "$serverId/$dim/${pos.key}"

        fun empty() = XaeroSyncMetadata(HashMap())

        fun load(folder: Path): XaeroSyncMetadata {
            val bytes = try {
                Files.newInputStream(folder.resolve(FILE_NAME)).use { it.readNBytes(MAX_BYTES + 1) }
                    .takeIf { it.size <= MAX_BYTES } ?: return empty()
            } catch (_: NoSuchFileException) {
                return empty()
            } catch (_: IOException) {
                return empty()
            }
            val root = XaeroJson.parseObject(bytes, MAX_BYTES, 3) ?: return empty()
            if (root.long("v") != 1L) return empty()
            val regions = root["regions"] as? JsonObject ?: return empty()
            val out = HashMap<String, SyncedRecord>()
            for ((k, v) in regions.entrySet()) {
                if (!keyPattern.matches(k)) continue
                val o = v as? JsonObject ?: continue
                val t = o.long("t") ?: continue
                val m = o.long("m") ?: continue
                val s = o.long("s") ?: continue
                out[k] = SyncedRecord(t, m, s)
            }
            return XaeroSyncMetadata(out)
        }
    }
}
