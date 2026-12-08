package net.empirespierce.kingdoms;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/**
 * PlaceholderAPI placeholders. Only loaded if PlaceholderAPI is installed.
 *   %epk_kingdom%  kingdom name, or empty
 *   %epk_role%     King / Lord / Member, or empty
 *   %epk_prefix%   the chat prefix, e.g. "***Atreides "
 *   %epk_team%     kingdom id; for players with no kingdom a value unique to them.
 *                  Point NotBounties' team placeholder at this so kingdom-mates can't claim each other's
 *                  bounties, while two kingdomless players are NOT treated as teammates.
 */
final class KingdomsExpansion extends PlaceholderExpansion {
    private final KingdomsPlugin plugin;

    KingdomsExpansion(KingdomsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String getIdentifier() { return "epk"; }
    @Override public String getAuthor() { return "Empires Pierce"; }
    @Override public String getVersion() { return plugin.getPluginMeta().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (player == null) return "";
        Kingdom k = plugin.kingdoms().kingdomOf(player.getUniqueId());
        return switch (params.toLowerCase()) {
            case "kingdom" -> k == null ? "" : k.name;
            case "role" -> k == null ? "" : switch (k.roleOf(player.getUniqueId())) {
                case KING -> "King";
                case LORD -> "Lord";
                case MEMBER -> "Member";
            };
            case "prefix" -> plugin.chatPrefix(player.getUniqueId());
            case "team" -> k == null ? "none-" + player.getUniqueId() : "k" + k.id;
            default -> null;
        };
    }
}
