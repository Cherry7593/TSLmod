package cn.zenoxs.tslmod.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CommunityLinksTest {
    private val official = "https://zenoxs.cn"

    @Test
    fun `post links on the configured site are recognized`() {
        // 服务端插件发的形状：^https://zenoxs\.cn/community/\d+$
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88", official))
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88/", official), "结尾斜杠")
        assertEquals("88", CommunityLinks.postId("https://ZENOXS.CN/community/88", official), "主机名大小写不敏感")
        assertEquals("88", CommunityLinks.postId("HTTPS://zenoxs.cn/community/88", official), "协议大小写不敏感")
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88?from=game", official), "忽略查询串")
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88#comments", official), "忽略锚点")
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88/?a=1#b", official))
        assertEquals("12345678901234567890", CommunityLinks.postId("https://zenoxs.cn/community/12345678901234567890", official))
        val long = "9".repeat(40)
        assertEquals(long, CommunityLinks.postId("https://zenoxs.cn/community/$long", official), "超长数字也算帖子链接，由详情页报不存在")
        assertEquals("88", CommunityLinks.postId("https://zenoxs.cn/community/88", "https://zenoxs.cn/"), "baseUrl 带结尾斜杠")
    }

    @Test
    fun `everything else is left to vanilla`() {
        val rejected = listOf(
            "https://zenoxs.cn/community",
            "https://zenoxs.cn/community/",
            "https://zenoxs.cn/community/me",
            "https://zenoxs.cn/community/new",
            "https://zenoxs.cn/community/topics/88",
            "https://zenoxs.cn/community/88/comments",
            "https://zenoxs.cn/community/12abc",
            "https://zenoxs.cn/community/-1",
            "https://zenoxs.cn/community/88//",
            "https://zenoxs.cn/community/%38%38",
            "https://zenoxs.cn/Community/88",
            "https://zenoxs.cn//community/88",
            "https://zenoxs.cn/x/community/88",
            "https://evil.example/community/88",
            "https://zenoxs.cn.evil.example/community/88",
            "https://sub.zenoxs.cn/community/88",
            "http://zenoxs.cn/community/88",
            "https://zenoxs.cn:443/community/88",
            "https://zenoxs.cn:8443/community/88",
            "https://user@zenoxs.cn/community/88",
            "https://user:pw@zenoxs.cn/community/88",
            "/community/88",
            "zenoxs.cn/community/88",
            "mailto:a@zenoxs.cn",
            "https://zenoxs.cn/community/8 8",
            "not a url at all",
        )
        for (url in rejected) assertNull(CommunityLinks.postId(url, official), url)
    }

    @Test
    fun `custom base urls match by scheme, host, port and path prefix`() {
        val local = "http://127.0.0.1:3000"
        assertEquals("7", CommunityLinks.postId("http://127.0.0.1:3000/community/7", local))
        assertEquals("7", CommunityLinks.postId("http://127.0.0.1:3000/community/7/", local))
        assertNull(CommunityLinks.postId("https://zenoxs.cn/community/7", local), "官网链接不归本地预览")
        assertNull(CommunityLinks.postId("http://127.0.0.1:3001/community/7", local), "端口不同")
        assertNull(CommunityLinks.postId("http://127.0.0.1/community/7", local), "缺端口")
        assertNull(CommunityLinks.postId("https://127.0.0.1:3000/community/7", local), "协议不同")
        assertNull(CommunityLinks.postId("http://localhost:3000/community/7", local), "主机不同")

        val sub = "https://example.com/tsl"
        assertEquals("5", CommunityLinks.postId("https://example.com/tsl/community/5", sub))
        assertNull(CommunityLinks.postId("https://example.com/community/5", sub))
        assertNull(CommunityLinks.postId("https://example.com/tslx/community/5", sub))
        assertNull(CommunityLinks.postId("https://zenoxs.cn/community/5", "not a url"))
    }
}
