package cn.zenoxs.tslmod.xaero

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Xaero 区域 `.zip` 的安全校验与原子落盘；文件名只由整数坐标拼出，不接受外部路径片段。 */
object XaeroRegionFiles {
    const val MAX_ZIP_BYTES = 8L * 1024 * 1024
    /** 解压后 `region.xaero` 的上限，防 ZIP 炸弹。 */
    const val MAX_ENTRY_BYTES = 128L * 1024 * 1024
    const val MAX_ENTRIES = 16
    const val REGION_ENTRY = "region.xaero"

    fun fileName(pos: RegionPos) = "${pos.x}_${pos.z}.zip"
    fun tempName(pos: RegionPos) = ".tsl-sync-${pos.x}_${pos.z}.tmp"

    /** 本地现状；不存在、是目录或符号链接时视为缺失或不可写（返回 null / 抛出由调用方决定）。 */
    fun localState(folder: Path, pos: RegionPos): LocalRegion? = try {
        val attrs = Files.readAttributes(folder.resolve(fileName(pos)), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile) LocalRegion(attrs.lastModifiedTime().toMillis(), attrs.size()) else null
    } catch (_: NoSuchFileException) {
        null
    }

    /** 目标位置是否是“不是普通文件的东西”（目录、链接等）；这种情况绝不覆盖。 */
    fun targetBlocked(folder: Path, pos: RegionPos): Boolean {
        val target = folder.resolve(fileName(pos))
        return Files.exists(target, NOFOLLOW_LINKS) && !Files.isRegularFile(target, NOFOLLOW_LINKS)
    }

    /**
     * 把下载内容写到同目录临时文件并校验；不合格时删除临时文件并返回 null。
     * 调用方须保证同一时刻只有一个写者持有该临时路径；残留的旧临时文件会先被删掉再以 `CREATE_NEW` 新建。
     */
    fun writeTemp(folder: Path, pos: RegionPos, bytes: ByteArray): Path? {
        if (bytes.isEmpty() || bytes.size > MAX_ZIP_BYTES) return null
        Files.createDirectories(folder)
        val temp = folder.resolve(tempName(pos))
        if (Files.isSymbolicLink(temp) || Files.isDirectory(temp, NOFOLLOW_LINKS)) return null
        Files.deleteIfExists(temp)
        try {
            Files.write(temp, bytes, CREATE_NEW, WRITE)
            if (validZip(temp)) return temp
        } catch (e: IOException) {
            Files.deleteIfExists(temp)
            throw e
        }
        Files.deleteIfExists(temp)
        return null
    }

    /** 合法 ZIP：大小受限、条目数受限、条目名安全，必须含非空的 `region.xaero` 且能完整解压。 */
    fun validZip(path: Path): Boolean {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return false
        val size = Files.size(path)
        if (size !in 1..MAX_ZIP_BYTES) return false
        return try {
            ZipFile(path.toFile()).use { zip ->
                val entries = zip.entries().toList()
                if (entries.size !in 1..MAX_ENTRIES) return false
                if (entries.any { e -> e.name.startsWith('/') || '\\' in e.name || e.name.split('/').any { it == ".." } }) return false
                val region = zip.getEntry(REGION_ENTRY)?.takeIf { !it.isDirectory } ?: return false
                if (region.size > MAX_ENTRY_BYTES) return false
                var total = 0L
                val buffer = ByteArray(16 * 1024)
                zip.getInputStream(region).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY_BYTES) return false
                    }
                }
                total > 0
            }
        } catch (_: ZipException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    /**
     * 发布原本缺失的区域，绝不覆盖已存在的文件：先设好 mtime，再用硬链接原子地“仅在不存在时创建”。
     * 目标已被抢先创建时返回 null（并删除临时文件）。文件系统不支持硬链接时退回不带 REPLACE_EXISTING 的移动。
     */
    fun publishNew(temp: Path, folder: Path, pos: RegionPos, mtimeMs: Long): LocalRegion? {
        val target = folder.resolve(fileName(pos))
        try {
            Files.setLastModifiedTime(temp, FileTime.fromMillis(mtimeMs))
            try {
                Files.createLink(target, temp)
            } catch (_: FileAlreadyExistsException) {
                return null
            } catch (_: UnsupportedOperationException) {
                try { Files.move(temp, target) } catch (_: FileAlreadyExistsException) { return null }
            } catch (_: FileSystemException) {
                if (Files.exists(target, NOFOLLOW_LINKS)) return null
                try { Files.move(temp, target) } catch (_: FileAlreadyExistsException) { return null }
            }
        } finally {
            Files.deleteIfExists(temp)
        }
        return localState(folder, pos) ?: throw IOException("写入后找不到 $target")
    }

    /** 原子覆盖目标并把 mtime 设为服务端版本时间；返回写盘后的本地指纹。 */
    fun commit(temp: Path, folder: Path, pos: RegionPos, mtimeMs: Long): LocalRegion {
        val target = folder.resolve(fileName(pos))
        if (targetBlocked(folder, pos)) {
            Files.deleteIfExists(temp)
            throw IOException("目标不是普通文件，拒绝覆盖：$target")
        }
        try {
            try {
                Files.move(temp, target, REPLACE_EXISTING, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
        Files.setLastModifiedTime(target, FileTime.fromMillis(mtimeMs))
        return localState(folder, pos) ?: throw IOException("写入后找不到 $target")
    }
}
