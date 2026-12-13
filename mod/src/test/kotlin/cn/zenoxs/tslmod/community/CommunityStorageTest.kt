package cn.zenoxs.tslmod.community

import cn.zenoxs.tslmod.CommunityConfig
import cn.zenoxs.tslmod.TslModConfig
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/** 令牌文件、401 清令牌、社区配置段与语言文件。 */
class CommunityStorageTest {
    @TempDir
    lateinit var dir: Path

    private val token = Secret("tslmod_" + "A".repeat(43))
    private val direct = java.util.concurrent.Executor { it.run() }
    private val tokenFile get() = dir.resolve("tslmod/community-token")
    private val configFile get() = dir.resolve("tslmod.json")

    @Test
    fun `token round trip lives in its own file, never in tslmod json`() {
        TslModConfig().save(configFile)
        val store = TokenStore(tokenFile)
        assertNull(store.read())
        store.write(token)
        assertEquals(token, store.read())
        assertEquals(token.value, Files.readString(tokenFile), "文件里只有令牌本身")
        assertFalse(Files.readString(configFile).contains("tslmod_"))
        assertFalse(TslModConfig.load(configFile).toString().contains("tslmod_"))
        assertTrue(Files.list(tokenFile.parent).use { s -> s.toList() } == listOf(tokenFile), "不留临时文件")
        assertTrue(store.delete())
        assertNull(store.read())
        assertFalse(store.delete())
    }

    @EnabledOnOs(OS.LINUX, OS.MAC)
    @Test
    fun `token file is owner read write only`() {
        val store = TokenStore(tokenFile)
        store.write(token)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile)))
        // 已存在且权限放宽的旧文件被覆盖后也收紧
        Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString("rw-r--r--"))
        store.write(Secret("tslmod_" + "B".repeat(43)))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile)))
    }

    @Test
    fun `tokens are kept per site so changing baseUrl never sends the official token elsewhere`() {
        val official = CommunityConfig.DEFAULT_BASE_URL
        assertEquals("community-token", TokenStore.fileNameFor(official, official))
        assertEquals("community-token", TokenStore.fileNameFor("https://ZENOXS.cn/", official))
        val local = TokenStore.fileNameFor("http://127.0.0.1:5002", official)
        assertTrue(local.matches(Regex("community-token-[0-9a-f]{12}")), local)
        assertTrue(local != TokenStore.fileNameFor("http://localhost:5002", official))
        // 只规范化 scheme 与主机名，路径大小写不同就是不同站点
        assertEquals(TokenStore.fileNameFor("HTTP://LOCALHOST:5002/App", official), TokenStore.fileNameFor("http://localhost:5002/App/", official))
        assertTrue(TokenStore.fileNameFor("http://localhost:5002/App", official) != TokenStore.fileNameFor("http://localhost:5002/app", official))
        TokenStore(dir.resolve(official.length.toString()).resolve("community-token")).write(token)
        assertNull(TokenStore(dir.resolve(official.length.toString()).resolve(local)).read())
    }

    @Test
    fun `malformed token files are ignored without being rewritten`() {
        Files.createDirectories(tokenFile.parent)
        for (bad in listOf("", "not-a-token", "Bearer tslmod_abc", "tslmod_short", "tslmod_" + "x".repeat(200), "tslmod_has space here")) {
            Files.writeString(tokenFile, bad)
            assertNull(TokenStore(tokenFile).read(), bad)
            assertEquals(bad, Files.readString(tokenFile))
        }
        Files.writeString(tokenFile, token.value + "\n")
        assertEquals(token, TokenStore(tokenFile).read())
        assertThrows(IllegalArgumentException::class.java) { TokenStore(tokenFile).write(Secret("oops")) }
    }

    @Test
    fun `401 clears only the token that was used`() {
        val store = TokenStore(tokenFile)
        store.write(token)
        val session = CommunitySession(store, io = direct)
        assertTrue(session.loggedIn)
        session.me = Me(Author("1", "喵喵", null, null), true)

        // 旧令牌的迟到 401 不影响重新登录后的新令牌
        val fresh = Secret("tslmod_" + "C".repeat(43))
        session.signIn(fresh, Author("1", "喵喵", null, null))
        assertTrue(session.me!!.canPublish, "同一账号重新登录保留已知的发帖资格")
        session.onUnauthorized(token)
        assertEquals(fresh, session.token)
        assertEquals(fresh, store.read())

        assertEquals(0, session.expiryCount, "没清掉当前令牌的 401 不算失效事件")
        val gen = session.generation
        session.onUnauthorized(fresh)
        assertNull(session.token); assertNull(session.me)
        assertTrue(session.expired)
        assertEquals(1, session.expiryCount)
        session.onUnauthorized(fresh)
        assertEquals(1, session.expiryCount, "同一令牌的重复 401 只算一次")
        // 旧会话迟到的 /me 不写回新登录
        session.signIn(token, Author("9", "新号", null, null))
        session.updateMe(gen, Me(Author("1", "喵喵", null, null), true))
        assertEquals("9", session.me!!.user.id)
        session.updateMe(session.generation, Me(Author("9", "新号", null, null), true))
        assertTrue(session.me!!.canPublish)
        session.onUnauthorized(token)
        assertFalse(Files.exists(tokenFile))
        assertFalse(CommunitySession(store, io = direct).loggedIn)
    }

    @Test
    fun `old config without community section reads defaults and stays untouched`() {
        val input = """{"schemaVersion":1,"chat":{"tabsEnabled":false},"xaero":{"radius":3}}"""
        Files.writeString(configFile, input)
        val config = TslModConfig.load(configFile)
        assertEquals(CommunityConfig(), config.community)
        assertEquals("https://zenoxs.cn", config.community.baseUrl)
        assertTrue(config.community.openLinksInGame, "旧配置没有开关时默认在游戏里打开")
        assertFalse(config.chat.tabsEnabled); assertEquals(3, config.xaero.radius)
        assertEquals(input, Files.readString(configFile), "读取不改写")
    }

    @Test
    fun `open links switch defaults on, reads independently and never rewrites on load`() {
        for ((input, expected) in listOf(
            """{"community":{"baseUrl":"http://127.0.0.1:3000"}}""" to CommunityConfig("http://127.0.0.1:3000", true),
            """{"community":{"openLinksInGame":false}}""" to CommunityConfig(openLinksInGame = false),
            """{"community":{"openLinksInGame":"false","baseUrl":7}}""" to CommunityConfig(),
            """{"community":{"openLinksInGame":null}}""" to CommunityConfig(),
            """{"community":[]}""" to CommunityConfig(),
        )) {
            Files.writeString(configFile, input)
            assertEquals(expected, TslModConfig.load(configFile).community, input)
            assertEquals(input, Files.readString(configFile), "读取不改写")
        }
        val off = TslModConfig(community = CommunityConfig(openLinksInGame = false))
        off.save(configFile)
        assertEquals(off, TslModConfig.load(configFile))
        assertFalse((JsonParser.parseString(Files.readString(configFile)).asJsonObject["community"] as JsonObject)["openLinksInGame"].asBoolean)
    }

    @Test
    fun `community base url round trips and invalid values fall back`() {
        val next = TslModConfig(community = CommunityConfig("http://localhost:3000"))
        Files.writeString(configFile, """{"schemaVersion":1,"community":{"futureKey":1}}""")
        next.save(configFile)
        assertEquals(next, TslModConfig.load(configFile))
        val json = JsonParser.parseString(Files.readString(configFile)).asJsonObject
        assertEquals(1, (json["community"] as JsonObject)["futureKey"].asInt)

        fun read(value: String): String {
            Files.writeString(configFile, """{"community":{"baseUrl":$value}}""")
            return TslModConfig.load(configFile).community.baseUrl
        }
        assertEquals("https://zenoxs.cn", read("123"))
        assertEquals("https://zenoxs.cn", read("\"ftp://zenoxs.cn\""))
        assertEquals("https://zenoxs.cn", read("\"zenoxs.cn\""))
        assertEquals("https://zenoxs.cn", read("\"https://zenoxs.cn/?a=1\""))
        assertEquals("https://zenoxs.cn", read("\"https://user@zenoxs.cn\""))
        // 明文 http 只允许本机回环
        assertEquals("https://zenoxs.cn", read("\"http://zenoxs.cn\""))
        assertEquals("https://zenoxs.cn", read("\"http://192.168.1.2:5002\""))
        assertEquals("http://localhost:5002", read("\"http://localhost:5002/\""))
        assertEquals("http://127.0.0.1:5002", read("\"http://127.0.0.1:5002\""))
        assertEquals("http://[::1]:5002", read("\"http://[::1]:5002\""))
        assertEquals("https://preview.zenoxs.cn", read("\" https://preview.zenoxs.cn/ \""))
    }

    @Test
    fun `language files carry the finalized copy and matching keys`() {
        fun lang(name: String) = javaClass.getResourceAsStream("/assets/tslmod/lang/$name.json")!!.use {
            JsonParser.parseString(it.readAllBytes().toString(Charsets.UTF_8)).asJsonObject
        }
        val zh = lang("zh_cn"); val en = lang("en_us")
        val keys = CommunityText::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.isAccessible = true; it.get(null) as String }
            .filter { (it.startsWith("tslmod.community.") || it.startsWith("key.tslmod.")) && !it.endsWith(".") }
        assertTrue(keys.size >= 60, "共 ${keys.size} 个键")
        for (key in keys) {
            assertTrue(zh.has(key), "zh_cn 缺 $key"); assertTrue(en.has(key), "en_us 缺 $key")
        }
        FeedChannel.entries.forEach { assertTrue(zh.has(it.labelKey)) }
        val finalized = mapOf(
            CommunityText.PAUSE_BUTTON to "TSL 社区", CommunityText.KEY_OPEN to "打开 TSL 社区",
            CommunityText.SIGNED_OUT to "登录后就能在游戏里逛社区。", CommunityText.LOGIN to "登录",
            CommunityText.LOGIN_TITLE to "登录 TSL 社区",
            CommunityText.LOGIN_HINT to "在浏览器里打开下面的网址，核对验证码后点「授权登录」。",
            CommunityText.LOGIN_CODE to "验证码", CommunityText.LOGIN_OPEN_BROWSER to "打开浏览器",
            CommunityText.LOGIN_COPY_URL to "复制网址", CommunityText.CANCEL to "取消", CommunityText.LOGIN_RETRY to "重新获取",
            CommunityText.LOGIN_COPIED to "网址已复制", CommunityText.LOGIN_WAITING to "等待网页上确认…",
            CommunityText.LOGIN_SUCCESS to "登录成功，欢迎回来，%s", CommunityText.LOGIN_DENIED to "这次登录被取消了。",
            CommunityText.LOGIN_EXPIRED to "验证码过期了，点「重新获取」再来一次。",
            CommunityText.ERROR_NETWORK to "连不上官网，检查一下网络再试。", CommunityText.ERROR_UNAUTHORIZED to "登录已失效，请重新登录。",
            CommunityText.CHANNEL_ALL to "全部", CommunityText.CHANNEL_MOMENT to "动态", CommunityText.CHANNEL_THREAD to "长帖",
            CommunityText.REFRESH to "刷新", CommunityText.COMPOSE to "发动态", CommunityText.LOGOUT to "退出登录",
            CommunityText.LOGOUT_CONFIRM to "退出后需要重新授权才能用。", CommunityText.LOGOUT_YES to "退出", CommunityText.LOGOUT_NO to "再想想",
            CommunityText.LOADING to "加载中…", CommunityText.LOAD_MORE to "加载更多", CommunityText.NO_MORE to "没有更多了",
            CommunityText.EMPTY to "这里还空着。", CommunityText.PINNED to "置顶",
            CommunityText.TIME_JUST_NOW to "刚刚", CommunityText.TIME_MINUTES to "%s 分钟前", CommunityText.TIME_HOURS to "%s 小时前",
            CommunityText.TIME_DAYS to "%s 天前",
            CommunityText.LIKE to "点赞", CommunityText.LIKED to "已赞", CommunityText.COMMENTS to "评论 %s", CommunityText.EXPAND to "展开全文",
            CommunityText.IMAGE_FAILED to "图片加载失败",
            CommunityText.COMMENT_PLACEHOLDER to "说点什么…", CommunityText.SEND to "发送", CommunityText.REPLY to "回复",
            CommunityText.REPLY_TO to "回复 %s", CommunityText.CANCEL_REPLY to "取消回复", CommunityText.NO_COMMENTS to "还没有评论，来抢个沙发。",
            CommunityText.COMMENT_REMOVED to "这条评论已删除", CommunityText.MORE_REPLIES to "去官网看全部回复", CommunityText.COMMENT_SENT to "评论发出去了",
            CommunityText.COMPOSE_TITLE to "发动态", CommunityText.COMPOSE_PLACEHOLDER to "分享点什么…", CommunityText.COMPOSE_REMAINING to "还能写 %s 字",
            CommunityText.ADD_IMAGE to "添加图片", CommunityText.RECENT_SCREENSHOTS to "最近截图",
            CommunityText.DROP_HINT to "也可以把图片直接拖进这个窗口，最多 9 张。", CommunityText.PUBLISH to "发布",
            CommunityText.PUBLISHING to "发布中…", CommunityText.PUBLISHED to "发好了！",
            CommunityText.IMAGE_TOO_MANY to "最多 9 张图。", CommunityText.IMAGE_TOO_LARGE to "这张图太大了（单张不超过 30MB）。",
            CommunityText.IMAGE_UNSUPPORTED to "只支持 JPG、PNG、WebP 图片。", CommunityText.IMAGE_TOTAL_TOO_LARGE to "图片加起来太大了，少放几张再试。",
            CommunityText.COMPOSE_EMPTY to "写点字或加张图再发。", CommunityText.NO_SCREENSHOTS to "截图文件夹里还没有图。",
            CommunityText.ERROR_RATE_LIMITED to "操作太快了，歇一会儿再试。", CommunityText.ERROR_GENERIC to "出了点问题，稍后再试。",
            CommunityText.OPEN_IN_BROWSER to "用浏览器打开",
            CommunityText.CHANNEL_COMMISSION to "委托", CommunityText.CHANNEL_COLLECTION to "征集", CommunityText.CHANNEL_RECORD to "纪录",
            CommunityText.EMPTY_COMMISSION to "现在没有进行中的委托。", CommunityText.EMPTY_COLLECTION to "现在没有进行中的征集。",
        )
        for ((key, text) in finalized) assertEquals(text, zh[key].asString, key)
        assertEquals(keys.toSet(), finalized.keys + CommunityText.TITLE, "每个键都有定稿文案核对")
        assertEquals("TSL 社区", zh[CommunityText.TITLE].asString)
    }
}
