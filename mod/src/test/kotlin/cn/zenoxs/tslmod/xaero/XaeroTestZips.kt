package cn.zenoxs.tslmod.xaero

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object XaeroTestZips {
    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0 }) // 固定时间戳，字节可复现
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun region(seed: Int = 1, size: Int = 1024) = zip(XaeroRegionFiles.REGION_ENTRY to ByteArray(size) { (it * seed).toByte() })
}
