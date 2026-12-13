package cn.zenoxs.tslmod.client.mixin.community;

import cn.zenoxs.tslmod.client.community.CommunityLinkOpener;
import java.net.URI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 四版（1.21.11 / 26.1.2 / 26.2 / 26.3）原版打开网址都汇聚到 {@code static boolean Screen.clickUrlAction(Minecraft, Screen, URI)}：
 * ChatScreen 与 BookViewScreen 经 defaultHandleGameClickEvent → defaultHandleClickEvent，服务端对话框经 defaultHandleClickEvent，
 * DeathScreen 直接调用。签名四版一致，无需版本分支；目标不存在时 defaultRequire = 1 让加载直接失败，不会静默失效。
 */
@Mixin(Screen.class)
public abstract class ScreenClickUrlMixin {
    @Inject(method = CommunityLinkOpener.CLICK_URL_ACTION, at = @At("HEAD"), cancellable = true)
    private static void tslmod$openCommunityPost(Minecraft minecraft, Screen screen, URI uri, CallbackInfoReturnable<Boolean> cir) {
        if (CommunityLinkOpener.tryOpen(minecraft, screen, uri)) cir.setReturnValue(true);
    }
}
