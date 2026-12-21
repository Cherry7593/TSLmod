package cn.zenoxs.tslmod.compat

/**
 * 整合内置上游模组（McediaTV、TobysCamera、Chord）的纯配置与跨模组仲裁规则。
 * 不引用 Minecraft 客户端类，供 JUnit 5 直接回归测试。
 */
object BundledModsBridgeConfig {
    const val MCEDIA_NATIVE_VERSION = "1.3.4"

    val MCEDIA_NATIVE_MIRRORS: List<String> = listOf(
        "https://zenoxs.cn/files/d/%E6%9C%8D%E5%8A%A1%E5%99%A8%E9%80%82%E9%85%8DMOD%EF%BC%88%E6%8E%A8%E8%8D%90%EF%BC%89/TSLmod/mcedia-native/1.3.4",
        "https://github.com/tobyprime/McediaTV/releases/download/v1.4.9",
    )

    /** 对应 Mcedia 1.3.4 各平台原生解码库归档（mcedia-native-<platform>-1.3.4.zip）的固定 SHA-256。 */
    val MCEDIA_NATIVE_SHA256: Map<String, String> = mapOf(
        "windows-x86_64" to "ed407c3f7b94134ad0931cac7c1aa8c8dc88c2db28298dad6249d4574aa3cf36",
        "macosx-arm64" to "1eb45aa1bef6ce02cc092326ecd6d9d9d79652da566020e67e0a7d6aadc24541",
        "macosx-x86_64" to "e22cf24eaf7ac109d740640ad49f2bfe541ff6cb12cdafe334f18add872fcd85",
        "linux-x86_64" to "cc3818d5f6428c8756956dcd94555aff0820a7ea91ca0d61f9a8305851308275",
        "linux-arm64" to "724154275bc2ba0fe1db676ba58c6be536a7272f612679a2d71aee152e0f1e58",
    )

    /** 演奏乐器或打开相机取景器时，屏蔽 McediaTV 世界 UI 的射线与点击消费，防止误触电视控件。 */
    fun shouldSuppressMtvInput(chordPlaying: Boolean, cameraViewfinderOpen: Boolean): Boolean =
        chordPlaying || cameraViewfinderOpen

    /** 相机取景器打开或拍照藏名牌期间，隐藏 McediaTV 悬浮控件，防止按钮与提示被拍进照片。 */
    fun shouldSuppressMtvWorldUiRender(cameraHideNameTags: Boolean, cameraViewfinderOpen: Boolean): Boolean =
        cameraHideNameTags || cameraViewfinderOpen
}
