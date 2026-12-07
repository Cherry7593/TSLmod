package cn.zenoxs.tslmod.client.mixin.chat;

import cn.zenoxs.tslmod.chat.ChatMentions;
import cn.zenoxs.tslmod.client.chat.ChatTabs;
import cn.zenoxs.tslmod.client.TslModClient;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CommandSuggestions.class)
abstract class ChatMentionSuggestionsMixin {
    @Shadow @Final private EditBox input;

    // Only the plain-chat branch calls this overload. Slash commands use the dispatcher.
    @ModifyExpressionValue(method = "updateCommandInfo", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/commands/SharedSuggestionProvider;suggest(Ljava/lang/Iterable;Lcom/mojang/brigadier/suggestion/SuggestionsBuilder;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Suggestions> tslmod$mentionFallback(CompletableFuture<Suggestions> vanilla) {
        if (!TslModClient.INSTANCE.getConfig().getChat().getTabsEnabled() || !ChatTabs.INSTANCE.getState().getReady()
            || !ChatTabs.INSTANCE.chatOpen() || vanilla.isCompletedExceptionally()) return vanilla;
        Suggestions existing = vanilla.getNow(null);
        if (existing == null || !existing.isEmpty()) return vanilla;

        String text = input.getValue();
        int cursor = input.getCursorPosition();
        var match = ChatMentions.INSTANCE.completion(text, cursor, ChatTabs.INSTANCE.getState().getOnlinePlayers());
        if (match == null) return vanilla;
        // Brigadier replaces [@, cursor), leaving the rest of the draft untouched.
        var builder = new SuggestionsBuilder(text.substring(0, cursor), match.getStart());
        match.getNames().forEach(builder::suggest);
        return builder.buildFuture();
    }
}
