package cn.zenoxs.tslmod.community

import cn.zenoxs.tslmod.client.community.CommunityLinkOpener
import cn.zenoxs.tslmod.client.mixin.community.ScreenClickUrlMixin
import com.google.gson.JsonParser
import java.lang.reflect.Modifier
import java.net.URI
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * 每个 MC 版本各跑一遍（四版测试类路径各自带对应版本的原版类）：注入目标若在某版改名或改签名，构建即失败，
 * 不会等到进游戏才因 defaultRequire 崩溃，也不会静默不拦。
 */
class CommunityLinkMixinTest {
    @Test
    fun `click url target exists with the injected signature in this Minecraft version`() {
        val descriptor = CommunityLinkOpener.CLICK_URL_ACTION
        assertEquals("clickUrlAction", descriptor.substringBefore('('))
        val method = Screen::class.java.getDeclaredMethod("clickUrlAction", Minecraft::class.java, Screen::class.java, URI::class.java)
        assertTrue(Modifier.isStatic(method.modifiers), "clickUrlAction 应为 static")
        assertEquals(java.lang.Boolean.TYPE, method.returnType)
        assertEquals("(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;Ljava/net/URI;)Z", descriptor.substring(descriptor.indexOf('(')))
    }

    @Test
    fun `mixin injects at the head of that exact method and can cancel it`() {
        assertEquals(listOf(Type.getType(Screen::class.java)), mixinTargets(ScreenClickUrlMixin::class.java))
        val handler = ScreenClickUrlMixin::class.java.declaredMethods.single { it.isAnnotationPresent(Inject::class.java) }
        val inject = handler.getAnnotation(Inject::class.java)
        assertEquals(listOf(CommunityLinkOpener.CLICK_URL_ACTION), inject.method.toList())
        assertEquals("HEAD", inject.at.single().value)
        assertTrue(inject.cancellable)
        assertTrue(Modifier.isStatic(handler.modifiers), "目标是静态方法，处理器也必须是静态")
        assertEquals(listOf(Minecraft::class.java, Screen::class.java, URI::class.java, CallbackInfoReturnable::class.java), handler.parameterTypes.toList())
    }

    /** `@Mixin` 是 CLASS 保留（运行时反射读不到），直接从类文件读它的 value。 */
    private fun mixinTargets(type: Class<*>): List<Type> {
        val targets = ArrayList<Type>()
        val bytes = type.getResourceAsStream(type.simpleName + ".class")!!.use { it.readAllBytes() }
        ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
                if (descriptor != Type.getDescriptor(Mixin::class.java)) null else object : AnnotationVisitor(Opcodes.ASM9) {
                    override fun visitArray(name: String): AnnotationVisitor? = if (name != "value") null else object : AnnotationVisitor(Opcodes.ASM9) {
                        override fun visit(name: String?, value: Any) { targets += value as Type }
                    }
                }
        }, ClassReader.SKIP_CODE)
        return targets
    }

    @Test
    fun `mixin config is required, fails on missing injections and is registered in fabric mod json`() {
        fun json(path: String) = javaClass.getResourceAsStream(path).let { assertNotNull(it, path); it!!.use { s -> JsonParser.parseString(s.readAllBytes().toString(Charsets.UTF_8)).asJsonObject } }
        val config = json("/tslmod.community.mixins.json")
        assertTrue(config["required"].asBoolean)
        assertEquals(1, config["injectors"].asJsonObject["defaultRequire"].asInt)
        assertEquals("cn.zenoxs.tslmod.client.mixin.community", config["package"].asString)
        assertEquals(ScreenClickUrlMixin::class.java.packageName, config["package"].asString)
        assertEquals(listOf("ScreenClickUrlMixin"), config["client"].asJsonArray.map { it.asString })
        val mixins = json("/fabric.mod.json")["mixins"].asJsonArray.map { it.asJsonObject["config"].asString }
        assertTrue("tslmod.community.mixins.json" in mixins, "$mixins")
    }
}
