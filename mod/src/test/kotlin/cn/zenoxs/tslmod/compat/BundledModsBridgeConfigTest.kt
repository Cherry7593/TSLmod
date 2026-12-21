package cn.zenoxs.tslmod.compat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BundledModsBridgeConfigTest {
    @Test
    fun nativeSha256PinsCoverAllFiveSupportedPlatformsWithValidHex() {
        val expectedPlatforms = setOf(
            "windows-x86_64",
            "macosx-arm64",
            "macosx-x86_64",
            "linux-x86_64",
            "linux-arm64",
        )
        assertEquals(expectedPlatforms, BundledModsBridgeConfig.MCEDIA_NATIVE_SHA256.keys)
        val hex64 = Regex("^[0-9a-f]{64}$")
        for ((platform, sha256) in BundledModsBridgeConfig.MCEDIA_NATIVE_SHA256) {
            assertTrue(hex64.matches(sha256), "平台 $platform 的 SHA-256 格式不合法：$sha256")
        }
        assertTrue(BundledModsBridgeConfig.MCEDIA_NATIVE_MIRRORS.first().startsWith("https://zenoxs.cn/"))
    }

    @Test
    fun suppressesMtvInputWhenChordOrCameraActive() {
        assertFalse(BundledModsBridgeConfig.shouldSuppressMtvInput(chordPlaying = false, cameraViewfinderOpen = false))
        assertTrue(BundledModsBridgeConfig.shouldSuppressMtvInput(chordPlaying = true, cameraViewfinderOpen = false))
        assertTrue(BundledModsBridgeConfig.shouldSuppressMtvInput(chordPlaying = false, cameraViewfinderOpen = true))
        assertTrue(BundledModsBridgeConfig.shouldSuppressMtvInput(chordPlaying = true, cameraViewfinderOpen = true))
    }

    @Test
    fun suppressesMtvWorldUiRenderWhileCameraCapturesOrFrames() {
        assertFalse(
            BundledModsBridgeConfig.shouldSuppressMtvWorldUiRender(
                cameraHideNameTags = false,
                cameraViewfinderOpen = false,
            ),
        )
        assertTrue(
            BundledModsBridgeConfig.shouldSuppressMtvWorldUiRender(
                cameraHideNameTags = true,
                cameraViewfinderOpen = false,
            ),
        )
        assertTrue(
            BundledModsBridgeConfig.shouldSuppressMtvWorldUiRender(
                cameraHideNameTags = false,
                cameraViewfinderOpen = true,
            ),
        )
    }
}
