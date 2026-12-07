package cn.zenoxs.tslmod.client.mixin.chat;

import java.util.List;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
//? if >=26.1 {
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.chat.GuiMessage;
//?} else {
/*import net.minecraft.client.GuiMessage;
*///?}

/**
 * 分栏 ChatComponent 用：绕过公开的 addMessage（它会写 [CHAT] 日志），直接走原版的显示队列与消息队列。
 * 字段 / 方法名在 1.21.11、26.1.2、26.2、26.3 的字节码里一致；GuiMessage 自 26.1 起移到 multiplayer.chat。
 */
@Mixin(ChatComponent.class)
public interface ChatComponentTabAccessor {
    @Accessor("allMessages")
    List<GuiMessage> tslmod$allMessages();

    @Accessor("trimmedMessages")
    List<GuiMessage.Line> tslmod$trimmedMessages();

    @Invoker("getLineHeight")
    int tslmod$lineHeight();

    //? if <26.1 {
    /*@Invoker("isChatHidden")
    boolean tslmod$isChatHidden();
    *///?}

    @Accessor("chatScrollbarPos")
    int tslmod$scrollPos();

    @Invoker("addMessageToQueue")
    void tslmod$addMessageToQueue(GuiMessage message);

    @Invoker("addMessageToDisplayQueue")
    void tslmod$addMessageToDisplayQueue(GuiMessage message);

    //? if >=26.1 {
    @Accessor("visibleMessageFilter")
    Predicate<GuiMessage> tslmod$visibleMessageFilter();
    //?}
}
