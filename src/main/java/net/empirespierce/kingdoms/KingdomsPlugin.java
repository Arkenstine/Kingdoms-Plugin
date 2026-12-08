package net.empirespierce.kingdoms;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class KingdomsPlugin extends JavaPlugin implements Listener {
    private final Settings settings = new Settings();
    private KingdomManager kingdoms;
    private LockService locks;
    private final Set<UUID> bypass = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings.load(getConfig(), getLogger());
        kingdoms = new KingdomManager(this);
        kingdoms.load();
        locks = new LockService(this);

        var pm = getServer().getPluginManager();
        pm.registerEvents(this, this);
        pm.registerEvents(new BlockListener(this), this);
        pm.registerEvents(new EntityListener(this), this);
        pm.registerEvents(new HorseStorageListener(this), this);
        if (settings.chatEnabled) pm.registerEvents(new ChatListener(this), this);

        KingdomCommand cmd = new KingdomCommand(this);
        PluginCommand pc = getCommand("kingdom");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }

        if (pm.isPluginEnabled("PlaceholderAPI")) {
            PapiHook.register(this);
            getLogger().info("PlaceholderAPI found: %epk_kingdom%, %epk_role%, %epk_prefix%, %epk_team% registered.");
        }

        // Falls, inactive Kings and inactive kingdoms. Every 5 minutes is plenty; it only walks the kingdom list.
        long period = 20L * 60 * 5;
        getServer().getScheduler().runTaskTimer(this, this::housekeeping, period, period);
        getLogger().info("Loaded " + kingdoms.all().size() + " kingdoms, " + settings.lockKinds.size() + " lockable block types.");
    }

    @Override
    public void onDisable() {
        if (kingdoms != null) {
            kingdoms.save();
            kingdoms.shutdown();
        }
    }

    Settings cfg() { return settings; }
    KingdomManager kingdoms() { return kingdoms; }
    LockService locks() { return locks; }

    void reload() {
        reloadConfig();
        settings.load(getConfig(), getLogger());
    }

    // ---------- admin bypass ----------

    boolean bypassing(Player p) {
        return !bypass.isEmpty() && bypass.contains(p.getUniqueId());
    }

    boolean toggleBypass(Player p) {
        if (!bypass.remove(p.getUniqueId())) {
            bypass.add(p.getUniqueId());
            getLogger().info("[admin] " + p.getName() + " turned bypass ON");
            return true;
        }
        getLogger().info("[admin] " + p.getName() + " turned bypass OFF");
        return false;
    }

    /** Logs only when bypass was actually what let the player in. */
    void logBypass(Player p, int owner, String what) {
        if (owner == 0 || !bypassing(p)) return;
        if (kingdoms.kingdomIdOf(p.getUniqueId()) == owner) return;
        getLogger().info("[admin-bypass] " + p.getName() + " " + what + " (owner: " + kingdomName(owner) + ")");
    }

    // ---------- shared helpers ----------

    String kingdomName(int id) {
        Kingdom k = kingdoms.get(id);
        return k == null ? "nobody" : k.name;
    }

    /** "***Atreides ", "**Atreides ", "Atreides ", or "" with no kingdom. Safe from the async chat thread. */
    String chatPrefix(UUID player) {
        Kingdom k = kingdoms.kingdomOf(player);
        if (k == null) return "";
        String mark = switch (k.roleOf(player)) {
            case KING -> settings.kingMark;
            case LORD -> settings.lordMark;
            case MEMBER -> "";
        };
        return mark + k.name + " ";
    }

    void broadcast(String msg) {
        Bukkit.getServer().broadcast(Component.text(msg));
    }

    void tellKingdom(Kingdom k, String msg) {
        for (UUID m : k.members.keySet()) {
            Player p = Bukkit.getPlayer(m);
            if (p != null) p.sendMessage(msg);
        }
    }

    // ---------- join/quit ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        kingdoms.seen(e.getPlayer(), false);
        Kingdom k = kingdoms.kingdomOf(e.getPlayer().getUniqueId());
        if (k != null && k.isFalling()) {
            e.getPlayer().sendMessage("§c" + k.name + " is falling. Its locks dissolve in "
                    + hoursLeft(k) + "h unless the King runs /kingdom disband cancel.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        kingdoms.seen(e.getPlayer(), true);
        bypass.remove(e.getPlayer().getUniqueId());
    }

    long hoursLeft(Kingdom k) {
        long end = k.fallingSince + TimeUnit.HOURS.toMillis(settings.disbandGraceHours);
        return Math.max(0, TimeUnit.MILLISECONDS.toHours(end - System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(59)));
    }

    // ---------- housekeeping ----------

    private void housekeeping() {
        long now = System.currentTimeMillis();
        long grace = TimeUnit.HOURS.toMillis(settings.disbandGraceHours);
        long kingIdle = TimeUnit.DAYS.toMillis(settings.kingInactiveDays);
        long realmIdle = TimeUnit.DAYS.toMillis(settings.kingdomInactiveDays);

        for (Kingdom k : new ArrayList<>(kingdoms.all())) {
            if (k.isFalling()) {
                if (now - k.fallingSince >= grace) {
                    kingdoms.dissolve(k);
                    broadcast("§7The kingdom of " + k.name + " has fallen. Its locks are gone.");
                }
                continue;
            }

            boolean anyActive = false;
            for (UUID m : k.members.keySet()) {
                if (now - kingdoms.lastSeen(m) < realmIdle) { anyActive = true; break; }
            }
            if (!anyActive) {
                kingdoms.startFall(k);
                broadcast("§7The kingdom of " + k.name + " has been abandoned and will fall in "
                        + settings.disbandGraceHours + " hours.");
                continue;
            }

            if (k.king != null && now - kingdoms.lastSeen(k.king) >= kingIdle) {
                UUID heir = heir(k, now, kingIdle);
                if (heir != null) {
                    String old = kingdoms.nameOf(k.king);
                    kingdoms.crown(k, heir);
                    tellKingdom(k, "§6" + old + " has been absent too long. " + kingdoms.nameOf(heir)
                            + " is now King of " + k.name + ".");
                    getLogger().info("Succession in " + k.name + ": " + old + " -> " + kingdoms.nameOf(heir));
                }
            }
        }
    }

    /** Longest-serving active Lord, else longest-serving active member. Members map is in join order. */
    private UUID heir(Kingdom k, long now, long idle) {
        UUID member = null;
        for (Map.Entry<UUID, Long> e : k.members.entrySet()) {
            UUID id = e.getKey();
            if (id.equals(k.king) || now - kingdoms.lastSeen(id) >= idle) continue;
            if (k.lords.contains(id)) return id;
            if (member == null) member = id;
        }
        return member;
    }

    static List<String> onlineNames() {
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        return out;
    }
}
