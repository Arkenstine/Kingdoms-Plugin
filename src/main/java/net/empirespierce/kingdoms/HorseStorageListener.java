package net.empirespierce.kingdoms;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps claims attached to horses that BetterHorses stores as saddle items.
 *
 *  /horse despawn on a claimed mount: the mount keeps counting toward the kingdom's cap, and the saddle
 *  BetterHorses hands out is tagged with "kingdomId|mountId".
 *  /horse spawn (or right-click spawning) with a tagged saddle: the new horse is claimed again under the
 *  same mount id, so the count doesn't double.
 *
 * Nothing here runs unless a player types /horse or right-clicks while holding a saddle, so it costs
 * nothing the rest of the time. The only always-on hook (creature spawns) exits on an empty map.
 */
final class HorseStorageListener implements Listener {
    private static final long PENDING_MILLIS = 3000;

    private record Despawn(int kingdomId, UUID mountId, List<ItemStack> saddlesBefore, long at) {}
    private record Spawn(int kingdomId, UUID mountId, long at) {}

    private final KingdomsPlugin plugin;
    private final LockService locks;
    /** player -> claimed mount they are despawning right now */
    private final Map<UUID, Despawn> despawning = new HashMap<>();
    /** mountId -> true once BetterHorses has actually removed the entity */
    private final Map<UUID, Boolean> removed = new HashMap<>();
    /** player -> tagged saddle they are spawning from right now */
    private final Map<UUID, Spawn> spawning = new HashMap<>();

    HorseStorageListener(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.locks = plugin.locks();
    }

    // ---------- noticing the command ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        String[] parts = e.getMessage().toLowerCase().split("\\s+");
        if (parts.length < 2) return;
        String cmd = parts[0].startsWith("/") ? parts[0].substring(1) : parts[0];
        int colon = cmd.indexOf(':');
        if (colon >= 0) cmd = cmd.substring(colon + 1);
        if (!cmd.equals("horse")) return;

        Player p = e.getPlayer();
        if (parts[1].equals("despawn")) noteDespawn(p);
        else if (parts[1].equals("spawn")) noteSpawn(p);
    }

    /** BetterHorses can also be set to spawn a horse by right-clicking with its saddle. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRightClick(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack hand = e.getItem();
        if (hand == null || hand.getType() != Material.SADDLE) return;
        noteSpawn(e.getPlayer());
    }

    private void noteDespawn(Player p) {
        Entity mount = p.getVehicle();
        if (mount == null || !plugin.cfg().mountTypes.contains(mount.getType())) return;
        int owner = locks.owner(mount);
        if (owner == 0) return;
        UUID mountId = locks.mountId(mount);
        despawning.put(p.getUniqueId(), new Despawn(owner, mountId, saddles(p.getInventory()), System.currentTimeMillis()));
        removed.put(mountId, false);
        // The saddle is given right after the command; look for it next tick, and once more a little later.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> tagSaddle(p.getUniqueId(), false), 1L);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> tagSaddle(p.getUniqueId(), true), 20L);
    }

    private void noteSpawn(Player p) {
        String tag = storedTag(p.getInventory().getItemInMainHand());
        if (tag == null) return;
        String[] kv = tag.split("\\|");
        try {
            spawning.put(p.getUniqueId(), new Spawn(Integer.parseInt(kv[0]), UUID.fromString(kv[1]),
                    System.currentTimeMillis()));
        } catch (RuntimeException ignored) {
            // malformed tag: treat as untagged
        }
    }

    // ---------- despawn: keep counting, tag the saddle ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent e) {
        if (e.getCause() != EntityRemoveEvent.Cause.PLUGIN || removed.isEmpty()) return;
        UUID id = locks.mountId(e.getEntity());
        if (removed.containsKey(id)) removed.put(id, true);
    }

    private void tagSaddle(UUID playerId, boolean lastTry) {
        Despawn d = despawning.get(playerId);
        if (d == null) return;
        Player p = plugin.getServer().getPlayer(playerId);
        if (p != null) {
            PlayerInventory inv = p.getInventory();
            List<ItemStack> before = new ArrayList<>(d.saddlesBefore());
            ItemStack[] contents = inv.getContents();
            for (int slot = 0; slot < contents.length; slot++) {
                ItemStack it = contents[slot];
                if (it == null || it.getType() != Material.SADDLE) continue;
                if (removeMatch(before, it)) continue;      // was already there before the command
                if (storedTag(it) != null) continue;        // already one of ours
                if (!hasForeignData(it)) continue;          // a plain saddle, not a stored horse
                ItemMeta meta = it.getItemMeta();
                meta.getPersistentDataContainer().set(locks.storedKey, PersistentDataType.STRING,
                        d.kingdomId() + "|" + d.mountId());
                it.setItemMeta(meta);
                inv.setItem(slot, it);
                finish(playerId, d);
                p.sendActionBar(Component.text("Stored horse stays claimed by " + plugin.kingdomName(d.kingdomId()) + ".",
                        NamedTextColor.GRAY));
                return;
            }
        }
        if (!lastTry) return;
        // No new saddle found. If the horse really left the world, it can't be tracked, so stop counting it.
        if (Boolean.TRUE.equals(removed.get(d.mountId()))) {
            plugin.kingdoms().removeMount(d.kingdomId(), d.mountId());
            if (p != null) p.sendMessage("§eCouldn't find the saddle for that horse. Claim it again after you spawn it.");
        }
        finish(playerId, d);
    }

    private void finish(UUID playerId, Despawn d) {
        despawning.remove(playerId);
        removed.remove(d.mountId());
    }

    // ---------- spawn: claim again under the same mount id ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (spawning.isEmpty()) return;
        LivingEntity ent = e.getEntity();
        if (!plugin.cfg().mountTypes.contains(ent.getType())) return;
        long now = System.currentTimeMillis();
        Location at = ent.getLocation();
        Iterator<Map.Entry<UUID, Spawn>> it = spawning.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Spawn> en = it.next();
            Spawn s = en.getValue();
            if (now - s.at() > PENDING_MILLIS) { it.remove(); continue; }
            Player p = plugin.getServer().getPlayer(en.getKey());
            if (p == null || !p.getWorld().equals(at.getWorld()) || p.getLocation().distanceSquared(at) > 100) continue;
            it.remove();
            Kingdom k = plugin.kingdoms().get(s.kingdomId());
            if (k == null) return; // kingdom is gone: horse comes back unclaimed
            locks.claim(ent, k.id, s.mountId());
            plugin.kingdoms().addMount(k, s.mountId()); // no-op if it was still counted
            return;
        }
    }

    // ---------- helpers ----------

    private String storedTag(ItemStack it) {
        if (it == null || it.getType() != Material.SADDLE || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(locks.storedKey, PersistentDataType.STRING);
    }

    /** A BetterHorses saddle carries the plugin's own data; a crafted or looted saddle carries none. */
    private boolean hasForeignData(ItemStack it) {
        if (!it.hasItemMeta()) return false;
        PersistentDataContainer pdc = it.getItemMeta().getPersistentDataContainer();
        String ours = locks.storedKey.getNamespace();
        for (NamespacedKey k : pdc.getKeys()) if (!k.getNamespace().equals(ours)) return true;
        return false;
    }

    private static List<ItemStack> saddles(PlayerInventory inv) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack it : inv.getContents()) if (it != null && it.getType() == Material.SADDLE) out.add(it.clone());
        return out;
    }

    private static boolean removeMatch(List<ItemStack> list, ItemStack it) {
        for (Iterator<ItemStack> i = list.iterator(); i.hasNext(); ) {
            if (i.next().equals(it)) { i.remove(); return true; }
        }
        return false;
    }
}
