package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.ApiResult
import cn.zenoxs.tslmod.community.CommunityImages
import cn.zenoxs.tslmod.community.LifoGate
import cn.zenoxs.tslmod.community.LruBudget
import com.mojang.blaze3d.platform.NativeImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory

/**
 * 社区图片纹理缓存（只在主线程上读写状态）：
 * - 远程图只用接口给的 `thumb` / `full` / `avatarUrl`（服务端已转 PNG），用原版 PNG 解码注册为动态纹理；
 * - 本地图（发动态的预览、最近截图）只为 PNG 生成缩略图，其他格式由界面显示文件名占位；
 * - 总像素与张数双重封顶的 LRU，淘汰时释放纹理；同时下载数有上限，后进先出（先下载刚滚进视野的）；
 * - 离开社区界面时 [releaseAll]：中止在途下载，迟到的解码结果直接丢弃。
 */
internal object CommunityTextures {
    sealed interface Entry {
        data object Loading : Entry
        data object Failed : Entry
        class Ready(val id: Identifier, val width: Int, val height: Int) : Entry
    }

    private val logger = LoggerFactory.getLogger("tslmod/community")
    private const val MAX_PIXELS = 24L * 1024 * 1024
    private const val MAX_TEXTURES = 192
    /** 解码前按 PNG 头拒绝的尺寸：服务端输出长边 ≤ 1024，本地截图允许到 8K。 */
    private const val MAX_REMOTE_EDGE = 4096
    private const val MAX_LOCAL_PIXELS = 8192L * 8192
    private const val LOCAL_THUMB_EDGE = 256

    private val entries = HashMap<String, Entry>()
    private val lru = LruBudget<String>(MAX_PIXELS, MAX_TEXTURES)
    private val downloads = LifoGate(4)
    private val cancels = HashMap<String, () -> Unit>()
    private val inflight = ConcurrentHashMap<String, CompletableFuture<*>>()
    private val counter = AtomicInteger()
    @Volatile
    private var generation = 0
    private val localIo = Executors.newSingleThreadExecutor { r -> Thread(r, "TSLmod-community-image").apply { isDaemon = true } }

    fun remote(url: String?): Entry {
        if (url.isNullOrEmpty()) return Entry.Failed
        return entries[url]?.also { if (it is Entry.Ready) lru.touch(url) } ?: startRemote(url)
    }

    fun local(path: Path): Entry {
        val key = "file:" + path.toAbsolutePath().normalize()
        return entries[key]?.also { if (it is Entry.Ready) lru.touch(key) } ?: startLocal(key, path)
    }

    /** 离开社区时释放全部纹理；进行中的下载与解码结果作废。 */
    fun releaseAll() {
        generation++
        cancels.values.forEach { it() }
        cancels.clear()
        inflight.values.forEach { it.cancel(true) }
        inflight.clear()
        val tm = CommunityMc.mc.textureManager
        for (entry in entries.values) if (entry is Entry.Ready) tm.release(entry.id)
        entries.clear()
        lru.clear()
    }

    private fun startRemote(url: String): Entry {
        entries[url] = Entry.Loading
        val gen = generation
        cancels[url] = downloads.submit {
            // 已离开社区的排队任务不再发请求；登记后再复查一次代次，和 releaseAll 的扫描互不漏掉
            if (gen != generation) return@submit CompletableFuture.completedFuture(null)
            val future = CommunityClient.api.image(url)
            inflight[url] = future
            future.whenComplete { _, _ -> inflight.remove(url, future) }
            if (gen != generation) future.cancel(true)
            future.thenApplyAsync({ result -> if (gen == generation) decodeRemote(result) else null }, localIo)
                .whenComplete { image, _ -> deliver(url, gen, image) }
            future
        }
        return Entry.Loading
    }

    private fun startLocal(key: String, path: Path): Entry {
        entries[key] = Entry.Loading
        val gen = generation
        CompletableFuture.supplyAsync({ if (gen == generation) decodeLocal(path) else null }, localIo).whenComplete { image, _ -> deliver(key, gen, image) }
        return Entry.Loading
    }

    private fun decodeRemote(result: ApiResult<ByteArray>): NativeImage? {
        val bytes = (result as? ApiResult.Ok)?.data ?: return null
        val (w, h) = CommunityImages.pngSize(bytes) ?: return null
        if (w > MAX_REMOTE_EDGE || h > MAX_REMOTE_EDGE) return null
        return read(bytes)
    }

    private fun decodeLocal(path: Path): NativeImage? {
        val bytes = try { Files.readAllBytes(path) } catch (_: Exception) { return null }
        val (w, h) = CommunityImages.pngSize(bytes) ?: return null
        if (w.toLong() * h > MAX_LOCAL_PIXELS) return null
        val full = read(bytes) ?: return null
        val scale = LOCAL_THUMB_EDGE.toDouble() / maxOf(full.width, full.height)
        if (scale >= 1.0) return full
        return full.use { src -> downscale(src, scale) }
    }

    private fun read(bytes: ByteArray): NativeImage? = try {
        NativeImage.read(bytes)
    } catch (e: Exception) {
        logger.debug("社区图片解码失败：{}", e.javaClass.simpleName)
        null
    }

    /** 每个目标像素取对应源区域的平均色，缩略图不出锯齿；格式与源一致，逐像素拷贝不关心通道顺序。 */
    private fun downscale(src: NativeImage, scale: Double): NativeImage {
        val w = maxOf(1, (src.width * scale).toInt())
        val h = maxOf(1, (src.height * scale).toInt())
        val out = NativeImage(w, h, false)
        for (y in 0 until h) {
            val sy0 = y * src.height / h; val sy1 = maxOf(sy0 + 1, (y + 1) * src.height / h)
            for (x in 0 until w) {
                val sx0 = x * src.width / w; val sx1 = maxOf(sx0 + 1, (x + 1) * src.width / w)
                // 区域较大时隔点采样，避免 8K 截图缩略时逐点求和太慢
                val step = maxOf(1, (sx1 - sx0) / 4)
                var a = 0L; var b = 0L; var c = 0L; var d = 0L; var n = 0
                var sy = sy0
                while (sy < sy1) {
                    var sx = sx0
                    while (sx < sx1) {
                        val p = src.getPixel(sx, sy)
                        a += p ushr 24 and 0xff; b += p ushr 16 and 0xff; c += p ushr 8 and 0xff; d += p and 0xff; n++
                        sx += step
                    }
                    sy += step
                }
                out.setPixel(x, y, ((a / n).toInt() shl 24) or ((b / n).toInt() shl 16) or ((c / n).toInt() shl 8) or (d / n).toInt())
            }
        }
        return out
    }

    private fun deliver(key: String, gen: Int, image: NativeImage?) {
        CommunityMc.mc.execute {
            if (gen != generation || entries[key] != Entry.Loading) { image?.close(); return@execute }
            cancels.remove(key)
            if (image == null) { entries[key] = Entry.Failed; return@execute }
            val id = Identifier.fromNamespaceAndPath("tslmod", "community/img_${counter.incrementAndGet()}")
            val texture = try {
                DynamicTexture({ "TSLmod community image" }, image)
            } catch (e: Exception) {
                image.close()
                entries[key] = Entry.Failed
                return@execute
            }
            CommunityMc.mc.textureManager.register(id, texture)
            entries[key] = Entry.Ready(id, image.width, image.height)
            for (evicted in lru.put(key, image.width.toLong() * image.height)) {
                (entries.remove(evicted) as? Entry.Ready)?.let { CommunityMc.mc.textureManager.release(it.id) }
            }
        }
    }
}
