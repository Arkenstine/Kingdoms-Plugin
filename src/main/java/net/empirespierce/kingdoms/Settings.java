package net.empirespierce.kingdoms;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.EntityType;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/** Config values, parsed once into enum sets/maps so every event check is a single O(1) lookup. */
final class Settings {
    int nameMin, nameMax, inviteExpireMinutes, joinCooldownHours, disbandGraceHours,
            kingInactiveDays, kingdomInactiveDays, mountCap, dismountWindowSeconds;
    boolean cooldownOnKick, outsiderTrading, eggBlockLocked, eggBlockEnder, chatEnabled;
    String kingMark, lordMark;

    final EnumSet<EntityType> claimable = EnumSet.noneOf(EntityType.class);
    final EnumSet<EntityType> mountTypes = EnumSet.noneOf(EntityType.class);
    final EnumMap<Material, LockService.Kind> lockKinds = new EnumMap<>(Material.class);

    void load(FileConfiguration c, Logger log) {
        nameMin = c.getInt("kingdoms.name-min-length", 3);
        nameMax = c.getInt("kingdoms.name-max-length", 16);
        inviteExpireMinutes = c.getInt("kingdoms.invite-expire-minutes", 10);
        joinCooldownHours = c.getInt("kingdoms.join-cooldown-hours", 24);
        cooldownOnKick = c.getBoolean("kingdoms.cooldown-applies-to-kicked", true);
        disbandGraceHours = c.getInt("kingdoms.disband-grace-hours", 48);
        kingInactiveDays = c.getInt("kingdoms.king-inactive-days", 14);
        kingdomInactiveDays = c.getInt("kingdoms.kingdom-inactive-days", 30);

        mountCap = c.getInt("mobs.mount-cap", 40);
        dismountWindowSeconds = c.getInt("mobs.dismount-damage-window-seconds", 10);
        outsiderTrading = c.getBoolean("mobs.allow-outsider-villager-trading", true);
        claimable.clear();
        mountTypes.clear();
        entities(c.getStringList("mobs.claimable"), claimable);
        entities(c.getStringList("mobs.mounts"), mountTypes);
        mountTypes.retainAll(claimable);

        eggBlockLocked = c.getBoolean("dragon-egg.block-in-locked-containers", true);
        eggBlockEnder = c.getBoolean("dragon-egg.block-in-ender-chests", false);

        chatEnabled = c.getBoolean("chat.enabled", true);
        kingMark = c.getString("chat.king-mark", "***");
        lordMark = c.getString("chat.lord-mark", "**");

        lockKinds.clear();
        // Order matters: later lists win, so a material listed twice takes the stricter-looking later kind.
        materials(c.getStringList("locks.stations"), LockService.Kind.STATION, log);
        materials(c.getStringList("locks.doors"), LockService.Kind.DOOR, log);
        materials(c.getStringList("locks.containers"), LockService.Kind.CONTAINER, log);
    }

    private static void entities(List<String> names, Set<EntityType> out) {
        for (String n : names) {
            try {
                out.add(EntityType.valueOf(n.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // Not in this Minecraft version (e.g. HAPPY_GHAST before 1.21.6): skip quietly.
            }
        }
    }

    private void materials(List<String> entries, LockService.Kind kind, Logger log) {
        for (String raw : entries) {
            String e = raw.trim();
            if (e.startsWith("#")) {
                Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_BLOCKS,
                        NamespacedKey.minecraft(e.substring(1).toLowerCase(Locale.ROOT)), Material.class);
                if (tag == null) { log.warning("Unknown block tag in config: " + e); continue; }
                for (Material m : tag.getValues()) lockKinds.put(m, kind);
            } else if (e.startsWith("*")) {
                String suffix = e.substring(1).toUpperCase(Locale.ROOT);
                for (Material m : Material.values()) {
                    if (!m.isLegacy() && m.isBlock() && m.name().endsWith(suffix)) lockKinds.put(m, kind);
                }
            } else {
                Material m = Material.matchMaterial(e);
                if (m != null && m.isBlock()) lockKinds.put(m, kind);
            }
        }
    }
}
