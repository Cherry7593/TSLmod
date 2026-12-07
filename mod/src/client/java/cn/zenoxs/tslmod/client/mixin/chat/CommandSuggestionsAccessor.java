package cn.zenoxs.tslmod.client.mixin.chat;

import java.util.List;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 原版命令用法提示（灰底小字）画在输入框上方第一行，正好是页签行的位置；非空时页签整行隐藏。
 * {@code commandUsage} 四个版本同名同类型。
 */
@Mixin(CommandSuggestions.class)
public interface CommandSuggestionsAccessor {
    @Accessor("commandUsage")
    List<FormattedCharSequence> tslmod$commandUsage();
}
