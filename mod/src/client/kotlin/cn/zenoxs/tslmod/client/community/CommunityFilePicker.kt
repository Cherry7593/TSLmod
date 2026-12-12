package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.CommunityImages
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
//? if >=26.3 {
import org.lwjgl.sdl.SDLDialog
import org.lwjgl.sdl.SDL_DialogFileCallback
import org.lwjgl.sdl.SDL_DialogFileFilter
import org.lwjgl.system.MemoryUtil
import org.lwjgl.system.Pointer
//?} else {
/*import org.lwjgl.system.MemoryStack
import org.lwjgl.util.tinyfd.TinyFileDialogs
*///?}

/**
 * 系统选图框（多选，过滤 jpg / jpeg / png / webp），结果在主线程回调。同一时间只开一个。
 * - 1.21.11 ~ 26.2：LWJGL 自带的 TinyFileDialogs，在后台线程里调用（它是阻塞的，不能卡住渲染线程）；
 * - 26.3 起原版改用 SDL3、不再附带 tinyfd：用 SDL 的异步选择框，回调里的路径切回主线程处理。
 */
internal object CommunityFilePicker {
    private val logger = LoggerFactory.getLogger("tslmod/community")
    private val open = AtomicBoolean(false)
    private const val FILTER_NAME = "JPG / PNG / WebP"

    fun pick(title: String, defaultDir: Path, onPicked: (List<Path>) -> Unit) {
        if (!open.compareAndSet(false, true)) return
        val deliver: (List<Path>) -> Unit = { paths ->
            CommunityMc.mc.execute {
                open.set(false)
                if (paths.isNotEmpty()) onPicked(paths)
            }
        }
        //? if >=26.3 {
        showSdl(defaultDir, deliver)
        //?} else {
        /*val thread = Thread({ deliver(showTinyfd(title, defaultDir)) }, "TSLmod-community-file-dialog")
        thread.isDaemon = true
        thread.start()
        *///?}
    }

    //? if >=26.3 {
    private fun showSdl(defaultDir: Path, deliver: (List<Path>) -> Unit) {
        // 过滤器与回调必须活到 SDL 调用回调为止，在回调里（或失败时）释放
        val filters = SDL_DialogFileFilter.malloc(1)
        val name = MemoryUtil.memUTF8(FILTER_NAME)
        val pattern = MemoryUtil.memUTF8(CommunityImages.DIALOG_PATTERNS.joinToString(";") { it.removePrefix("*.") })
        filters.get(0).set(name, pattern)
        var callback: SDL_DialogFileCallback? = null
        fun release() {
            MemoryUtil.memFree(name); MemoryUtil.memFree(pattern); filters.free()
            callback?.let { cb -> CommunityMc.mc.execute { cb.free() } }
        }
        callback = SDL_DialogFileCallback.create { _, fileList, _ ->
            val paths = ArrayList<Path>()
            if (fileList != 0L) {
                var i = 0
                while (true) {
                    val entry = MemoryUtil.memGetAddress(fileList + i.toLong() * Pointer.POINTER_SIZE)
                    if (entry == 0L) break
                    runCatching { Path.of(MemoryUtil.memUTF8(entry)) }.getOrNull()?.let(paths::add)
                    i++
                }
            }
            release()
            deliver(paths)
        }
        try {
            SDLDialog.SDL_ShowOpenFileDialog(callback, 0L, CommunityMc.mc.window.handle(), filters, defaultDir.toAbsolutePath().toString(), true)
        } catch (e: Throwable) {
            logger.warn("无法打开系统选图框：{}", e.javaClass.simpleName)
            release()
            deliver(emptyList())
        }
    }
    //?} else {
    /*private fun showTinyfd(title: String, defaultDir: Path): List<Path> = try {
        MemoryStack.stackPush().use { stack ->
            val filters = stack.mallocPointer(CommunityImages.DIALOG_PATTERNS.size)
            CommunityImages.DIALOG_PATTERNS.forEach { filters.put(stack.UTF8(it)) }
            filters.flip()
            val start = defaultDir.toAbsolutePath().toString() + java.io.File.separator
            val result = TinyFileDialogs.tinyfd_openFileDialog(title, start, filters, FILTER_NAME, true)
            result?.split('|')?.filter { it.isNotBlank() }?.mapNotNull { runCatching { Path.of(it) }.getOrNull() } ?: emptyList()
        }
    } catch (e: Throwable) {
        logger.warn("无法打开系统选图框：{}", e.javaClass.simpleName)
        emptyList()
    }
    *///?}
}
