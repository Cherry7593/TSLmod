package cn.zenoxs.tslmod.client.compat

import cn.zenoxs.tslmod.client.TslClientModule
import cn.zenoxs.tslmod.compat.BundledModsBridgeConfig
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.function.BooleanSupplier
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory

/**
 * 衔接内嵌的 McediaTV / TobysCamera / Chord：
 * 1. 向 McediaTV 注册 TSL 加速镜像与按平台固定的 SHA-256（无内置 30 MB 解码库时全平台安全按需下载）；
 * 2. 通过 MtvClientHooks 在弹琴或开相机取景器时抑制电视世界 UI 点击与悬浮按钮渲染，避免跨模组误触穿帮。
 */
object BundledModsCompatModule : TslClientModule {
    override val id: String = "bundled-compat"
    private val logger = LoggerFactory.getLogger("tslmod-compat")

    override fun install(version: String) {
        val loader = FabricLoader.getInstance()
        if (!loader.isModLoaded("mcedia_mtv")) {
            return
        }
        configureMcediaNativeRuntime()
        registerMtvArbitrationHooks(
            chordLoaded = loader.isModLoaded("chord"),
            cameraLoaded = loader.isModLoaded("tobyscamera"),
        )
    }

    private fun configureMcediaNativeRuntime() {
        try {
            val clazz = Class.forName("top.tobyprime.mcedia_mtv.client.MtvNativeRuntimeConfig")
            clazz.getMethod("setVersion", String::class.java)
                .invoke(null, BundledModsBridgeConfig.MCEDIA_NATIVE_VERSION)
            clazz.getMethod("registerMirrors", Collection::class.java)
                .invoke(null, BundledModsBridgeConfig.MCEDIA_NATIVE_MIRRORS)
            clazz.getMethod("registerSha256", Map::class.java)
                .invoke(null, BundledModsBridgeConfig.MCEDIA_NATIVE_SHA256)
        } catch (e: Throwable) {
            logger.warn("未能向 McediaTV 注入 TSL 解码库镜像配置，将沿用默认配置", e)
        }
    }

    private fun registerMtvArbitrationHooks(chordLoaded: Boolean, cameraLoaded: Boolean) {
        val chordPlaying = if (chordLoaded) findStaticBoolean("chord.client.PlayState", "isPlaying") else null
        val cameraOpen = if (cameraLoaded) {
            findStaticBoolean("dev.tobyscamera.fabric.CameraRuntimeState", "isViewfinderOpen")
        } else {
            null
        }
        val cameraHideNameTags = if (cameraLoaded) {
            findStaticBoolean("dev.tobyscamera.fabric.CameraRuntimeState", "hideNameTags")
        } else {
            null
        }
        if (chordPlaying == null && cameraOpen == null && cameraHideNameTags == null) {
            return
        }
        try {
            val hooks = Class.forName("top.tobyprime.mcedia_mtv.client.MtvClientHooks")
            val registerInput = hooks.getMethod("registerInputSuppressor", BooleanSupplier::class.java)
            val registerRender = hooks.getMethod("registerWorldUiRenderSuppressor", BooleanSupplier::class.java)

            if (chordPlaying != null || cameraOpen != null) {
                registerInput.invoke(
                    null,
                    BooleanSupplier {
                        BundledModsBridgeConfig.shouldSuppressMtvInput(
                            chordPlaying = invokeQuietly(chordPlaying),
                            cameraViewfinderOpen = invokeQuietly(cameraOpen),
                        )
                    },
                )
            }
            if (cameraHideNameTags != null || cameraOpen != null) {
                registerRender.invoke(
                    null,
                    BooleanSupplier {
                        BundledModsBridgeConfig.shouldSuppressMtvWorldUiRender(
                            cameraHideNameTags = invokeQuietly(cameraHideNameTags),
                            cameraViewfinderOpen = invokeQuietly(cameraOpen),
                        )
                    },
                )
            }
        } catch (e: Throwable) {
            logger.warn("未能向 McediaTV 注册跨模组输入/渲染仲裁钩子", e)
        }
    }

    private fun findStaticBoolean(className: String, methodName: String): MethodHandle? = try {
        val clazz = Class.forName(className)
        MethodHandles.publicLookup().findStatic(clazz, methodName, MethodType.methodType(Boolean::class.javaPrimitiveType))
    } catch (e: Throwable) {
        logger.debug("跳过未找到的状态查询方法 {}#{}", className, methodName, e)
        null
    }

    private fun invokeQuietly(handle: MethodHandle?): Boolean {
        if (handle == null) return false
        return try {
            handle.invokeExact() as Boolean
        } catch (_: Throwable) {
            false
        }
    }
}
