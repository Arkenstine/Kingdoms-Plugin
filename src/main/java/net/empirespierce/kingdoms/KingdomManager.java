package net.empirespierce.kingdoms;

import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Holds every kingdom in memory and saves to data.yml on every change.
 * The file is small (a few KB), written off the main thread, and swapped in atomically,
 * so a crash can never leave a half-written file or lose more than the last change.
 */
final class KingdomManager {
    private final KingdomsPlugin plugin;
    private final File dataFile;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "EPKingdoms-save");
        t.setDaemon(true);
        return t;
    });

    private final Map<Integer, Kingdom> byId = new HashMap<>();
    private final Map<String, Kingdom> byKey = new HashMap<>();
    /** Read from the async chat thread, so it must be concurrent. */
    private final ConcurrentHashMap<UUID, Integer> playerKingdom = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSeen = new HashMap<>();
    private final Map<UUID, Long> leftAt = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();
    /** Invites are short-lived and not saved. */
    private final Map<UUID, Integer> invites = new HashMap<>();
    private final Map<UUID, Long> inviteExpiry = new HashMap<>();
    private int nextId = 1;

    KingdomManager(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "data.yml");
    }

    // ---------- lookups ----------

    Kingdom get(int id) {
        return id <= 0 ? null : byId.get(id);
    }

    Kingdom byName(String name) {
        return byKey.get(nameKey(name));
    }

    Collection<Kingdom> all() {
        return byId.values();
    }

    /** 0 if the player has no kingdom. Safe from any thread. */
    int kingdomIdOf(UUID player) {
        Integer id = playerKingdom.get(player);
        return id == null ? 0 : id;
    }

    Kingdom kingdomOf(UUID player) {
        return get(kingdomIdOf(player));
    }

    boolean exists(int id) {
        return id > 0 && byId.containsKey(id);
    }

    String nameOf(UUID player) {
        String n = names.get(player);
        if (n != null) return n;
        n = Bukkit.getOfflinePlayer(player).getName();
        return n == null ? player.toString().substring(0, 8) : n;
    }

    long lastSeen(UUID player) {
        Player online = Bukkit.getPlayer(player);
        if (online != null) return System.currentTimeMillis();
        return lastSeen.getOrDefault(player, 0L);
    }

    long cooldownLeftMillis(UUID player) {
        Long left = leftAt.get(player);
        if (left == null) return 0;
        long until = left + TimeUnit.HOURS.toMillis(plugin.cfg().joinCooldownHours);
        return Math.max(0, until - System.currentTimeMillis());
    }

    /**
     * Normalised name used for uniqueness: case-insensitive and folds common look-alikes,
     * so "R0me" or "ROME_" can't impersonate "Rome".
     */
    static String nameKey(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toLowerCase().toCharArray()) {
            switch (c) {
                case '0' -> sb.append('o');
                case '1', '!', '|' -> sb.append('l');
                case '3' -> sb.append('e');
                case '4', '@' -> sb.append('a');
                case '5', '$' -> sb.append('s');
                case '7' -> sb.append('t');
                case 'i' -> sb.append('l');
                default -> {
                    if (Character.isLetterOrDigit(c)) sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    // ---------- mutations (each saves) ----------

    Kingdom create(String name, Player king) {
        Kingdom k = new Kingdom(nextId++, name);
        k.king = king.getUniqueId();
        k.members.put(king.getUniqueId(), System.currentTimeMillis());
        byId.put(k.id, k);
        byKey.put(nameKey(name), k);
        playerKingdom.put(king.getUniqueId(), k.id);
        save();
        return k;
    }

    void addMember(Kingdom k, UUID player) {
        k.members.put(player, System.currentTimeMillis());
        playerKingdom.put(player, k.id);
        invites.remove(player);
        inviteExpiry.remove(player);
        save();
    }

    /** Removes a non-King member. Applies the join cooldown when asked. */
    void removeMember(Kingdom k, UUID player, boolean cooldown) {
        k.members.remove(player);
        k.lords.remove(player);
        playerKingdom.remove(player);
        if (cooldown) leftAt.put(player, System.currentTimeMillis());
        save();
    }

    void setLord(Kingdom k, UUID player, boolean lord) {
        if (lord) k.lords.add(player); else k.lords.remove(player);
        save();
    }

    void crown(Kingdom k, UUID newKing) {
        UUID old = k.king;
        k.king = newKing;
        k.lords.remove(newKing);
        if (old != null && k.members.containsKey(old)) k.lords.add(old);
        save();
    }

    void rename(Kingdom k, String newName) {
        byKey.remove(nameKey(k.name));
        k.name = newName;
        byKey.put(nameKey(newName), k);
        save();
    }

    void startFall(Kingdom k) {
        k.fallingSince = System.currentTimeMillis();
        save();
    }

    void cancelFall(Kingdom k) {
        k.fallingSince = 0;
        save();
    }

    /**
     * Deletes the kingdom. Locks and claims are never scanned or rewritten: every lock stores a kingdom id,
     * and ids are never reused, so anything pointing at a deleted id simply reads as unlocked.
     */
    void dissolve(Kingdom k) {
        byId.remove(k.id);
        byKey.remove(nameKey(k.name));
        for (UUID m : k.members.keySet()) playerKingdom.remove(m);
        save();
    }

    void addMount(Kingdom k, UUID mount) {
        if (k.mounts.add(mount)) save();
    }

    void removeMount(int kingdomId, UUID mount) {
        Kingdom k = get(kingdomId);
        if (k != null && k.mounts.remove(mount)) save();
    }

    void invite(UUID player, Kingdom k) {
        invites.put(player, k.id);
        inviteExpiry.put(player, System.currentTimeMillis()
                + TimeUnit.MINUTES.toMillis(plugin.cfg().inviteExpireMinutes));
    }

    /** The kingdom id this player is invited to, or 0. */
    int inviteOf(UUID player) {
        Long exp = inviteExpiry.get(player);
        if (exp == null || exp < System.currentTimeMillis()) {
            invites.remove(player);
            inviteExpiry.remove(player);
            return 0;
        }
        Integer id = invites.get(player);
        return id == null ? 0 : id;
    }

    void seen(Player p, boolean quitting) {
        names.put(p.getUniqueId(), p.getName());
        lastSeen.put(p.getUniqueId(), System.currentTimeMillis());
        if (quitting) {
            invites.remove(p.getUniqueId());
            inviteExpiry.remove(p.getUniqueId());
        }
        save();
    }

    // ---------- persistence ----------

    void load() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        nextId = y.getInt("next-id", 1);
        ConfigurationSection ks = y.getConfigurationSection("kingdoms");
        if (ks != null) {
            for (String idStr : ks.getKeys(false)) {
                ConfigurationSection s = ks.getConfigurationSection(idStr);
                if (s == null) continue;
                Kingdom k = new Kingdom(Integer.parseInt(idStr), s.getString("name", "Kingdom" + idStr));
                k.king = uuid(s.getString("king"));
                k.fallingSince = s.getLong("falling-since", 0);
                ConfigurationSection mem = s.getConfigurationSection("members");
                if (mem != null) for (String u : mem.getKeys(false)) {
                    UUID id = uuid(u);
                    if (id != null) k.members.put(id, mem.getLong(u));
                }
                for (String u : s.getStringList("lords")) { UUID id = uuid(u); if (id != null) k.lords.add(id); }
                for (String u : s.getStringList("mounts")) { UUID id = uuid(u); if (id != null) k.mounts.add(id); }
                byId.put(k.id, k);
                byKey.put(nameKey(k.name), k);
                for (UUID m : k.members.keySet()) playerKingdom.put(m, k.id);
                nextId = Math.max(nextId, k.id + 1);
            }
        }
        ConfigurationSection ps = y.getConfigurationSection("players");
        if (ps != null) for (String u : ps.getKeys(false)) {
            UUID id = uuid(u);
            if (id == null) continue;
            ConfigurationSection s = ps.getConfigurationSection(u);
            if (s == null) continue;
            if (s.contains("name")) names.put(id, s.getString("name"));
            if (s.contains("seen")) lastSeen.put(id, s.getLong("seen"));
            if (s.contains("left")) leftAt.put(id, s.getLong("left"));
        }
    }

    /** Serialises on the calling (main) thread, writes on the save thread. */
    void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-id", nextId);
        for (Kingdom k : byId.values()) {
            String p = "kingdoms." + k.id + ".";
            y.set(p + "name", k.name);
            y.set(p + "king", k.king == null ? null : k.king.toString());
            if (k.fallingSince > 0) y.set(p + "falling-since", k.fallingSince);
            for (Map.Entry<UUID, Long> e : k.members.entrySet()) y.set(p + "members." + e.getKey(), e.getValue());
            y.set(p + "lords", strings(k.lords));
            y.set(p + "mounts", strings(k.mounts));
        }
        long cooldown = TimeUnit.HOURS.toMillis(plugin.cfg().joinCooldownHours);
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, String> e : names.entrySet()) {
            String p = "players." + e.getKey() + ".";
            y.set(p + "name", e.getValue());
            Long seen = lastSeen.get(e.getKey());
            if (seen != null) y.set(p + "seen", seen);
            Long left = leftAt.get(e.getKey());
            if (left != null && left + cooldown > now) y.set(p + "left", left);
        }
        final String text = y.saveToString();
        if (writer.isShutdown()) {
            write(text);
        } else {
            writer.execute(() -> write(text));
        }
    }

    private void write(String text) {
        try {
            Path target = dataFile.toPath();
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling("data.yml.tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save data.yml", e);
        }
    }

    void shutdown() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> strings(Collection<UUID> ids) {
        List<String> out = new ArrayList<>(ids.size());
        for (UUID id : ids) out.add(id.toString());
        return out;
    }

    private static UUID uuid(String s) {
        if (s == null) return null;
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
