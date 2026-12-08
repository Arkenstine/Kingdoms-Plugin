package net.empirespierce.kingdoms;

import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Puts the kingdom in front of the usual chat line: "***Atreides <unrealethan> hi" for the King,
 * "**" for Lords, nothing for members, and no prefix at all for players without a kingdom.
 * Wraps whatever renderer is already set, so other chat plugins keep working.
 */
final class ChatListener implements Listener {
    private final KingdomsPlugin plugin;

    ChatListener(KingdomsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        String prefix = plugin.chatPrefix(e.getPlayer().getUniqueId());
        if (prefix.isEmpty()) return;
        final Component tag = Component.text(prefix);
        final ChatRenderer inner = e.renderer();
        e.renderer((source, name, message, viewer) -> tag.append(inner.render(source, name, message, viewer)));
    }
}
