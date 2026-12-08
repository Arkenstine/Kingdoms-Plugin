package me.clip.placeholderapi.expansion;

import org.bukkit.OfflinePlayer;

/**
 * COMPILE-ONLY STUB. Not packaged into the plugin jar; the real class comes from PlaceholderAPI at runtime.
 * Mirrors the public signatures EPKingdoms uses.
 */
public abstract class PlaceholderExpansion {
    public abstract String getIdentifier();
    public abstract String getAuthor();
    public abstract String getVersion();
    public boolean persist() { return false; }
    public String onRequest(OfflinePlayer player, String params) { return null; }
    public boolean register() { return false; }
}
