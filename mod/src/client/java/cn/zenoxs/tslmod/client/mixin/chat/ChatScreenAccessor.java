package cn.zenoxs.tslmod.client.mixin.chat;

import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 聊天页签 UI 只读用：判断输入是否为命令、原版补全/用法提示是否正在显示，以便让位。
 * 两个字段四个版本同名（1.21.11 的 commandSuggestions 为包私有，26.x 为私有；input 均为 protected）。
 */
@Mixin(ChatScreen.class)
public interface ChatScreenAccessor {
    @Accessor("input")
    EditBox tslmod$input();

    @Accessor("commandSuggestions")
    CommandSuggestions tslmod$commandSuggestions();
}
