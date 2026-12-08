package net.empirespierce.kingdoms;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LeashHitch;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Claimed villagers and mounts. Every handler starts with an EnumSet check on the entity type,
 * so the thousands of damage events from ordinary mobs cost one bit test each.
 */
final class EntityListener implements Listener {
    private final KingdomsPlugin plugin;
    private final LockService locks;
    /** Mount UUID -> time until which it stays damageable after its kingdom rider got off. Tiny, self-pruning. */
    private final Map<UUID, Long> dismountWindow = new HashMap<>();

    EntityListener(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.locks = plugin.locks();
    }

    private int claimOwner(Entity e) {
        if (!plugin.cfg().claimable.contains(e.getType())) return 0;
        return locks.owner(e);
    }

    private boolean isMount(Entity e) {
        return plugin.cfg().mountTypes.contains(e.getType());
    }

    // ---------- damage ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        Entity ent = e.getEntity();
        if (!plugin.cfg().claimable.contains(ent.getType())) return;
        int owner = locks.owner(ent);
        if (owner == 0) return;
        EntityDamageEvent.DamageCause c = e.getCause();
        if (c == EntityDamageEvent.DamageCause.VOID || c == EntityDamageEvent.DamageCause.KILL) return;
        if (isMount(ent) && riddenByKingdom(ent, owner)) return;
        e.setCancelled(true);
    }

    /** Damageable only while someone from the owning kingdom is aboard, or just got off. */
    private boolean riddenByKingdom(Entity mount, int owner) {
        for (Entity rider : mount.getPassengers()) {
            if (rider instanceof Player p && plugin.kingdoms().kingdomIdOf(p.getUniqueId()) == owner) return true;
        }
        Long until = dismountWindow.get(mount.getUniqueId());
        return until != null && until > System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDismount(EntityDismountEvent e) {
        Entity mount = e.getDismounted();
        if (!(e.getEntity() instanceof Player p) || !isMount(mount)) return;
        int owner = locks.owner(mount);
        if (owner == 0 || plugin.kingdoms().kingdomIdOf(p.getUniqueId()) != owner) return;
        long now = System.currentTimeMillis();
        if (dismountWindow.size() > 256) dismountWindow.values().removeIf(t -> t < now);
        dismountWindow.put(mount.getUniqueId(), now + plugin.cfg().dismountWindowSeconds * 1000L);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMount(EntityMountEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        int owner = claimOwner(e.getMount());
        if (owner != 0 && !locks.canAccess(p, owner)) e.setCancelled(true);
    }

    // ---------- interaction, leashes, vehicles ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent e) {
        Entity ent = e.getRightClicked();
        Player p = e.getPlayer();
        if (ent instanceof LeashHitch hitch) {
            if (hitchHoldsOthers(hitch, p)) e.setCancelled(true);
            return;
        }
        int owner = claimOwner(ent);
        if (owner == 0 || locks.canAccess(p, owner)) return;
        if (ent.getType() == EntityType.VILLAGER && plugin.cfg().outsiderTrading) {
            ItemStack hand = p.getInventory().getItem(e.getHand());
            Material m = hand == null ? Material.AIR : hand.getType();
            if (m != Material.NAME_TAG && m != Material.LEAD) return; // trading is fine
        }
        e.setCancelled(true);
        p.sendActionBar(Component.text("Claimed by " + plugin.kingdomName(owner) + ".", NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLeash(PlayerLeashEntityEvent e) {
        int owner = claimOwner(e.getEntity());
        if (owner != 0 && !locks.canAccess(e.getPlayer(), owner)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUnleash(PlayerUnleashEntityEvent e) {
        int owner = claimOwner(e.getEntity());
        if (owner != 0 && !locks.canAccess(e.getPlayer(), owner)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHitchBreak(HangingBreakByEntityEvent e) {
        if (e.getEntity() instanceof LeashHitch hitch && e.getRemover() instanceof Player p && hitchHoldsOthers(hitch, p)) {
            e.setCancelled(true);
        }
    }

    /** True if this fence knot holds a mob claimed by a kingdom the player isn't in. Rare event, small scan. */
    private boolean hitchHoldsOthers(LeashHitch hitch, Player p) {
        for (Entity n : hitch.getNearbyEntities(10, 10, 10)) {
            if (n instanceof LivingEntity le && le.isLeashed() && hitch.equals(le.getLeashHolder())) {
                int owner = claimOwner(le);
                if (owner != 0 && !locks.canAccess(p, owner)) return true;
            }
        }
        return false;
    }

    /** Claimed villagers can't be pushed into boats or minecarts. Owners unclaim first to move them. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent e) {
        Entity entered = e.getEntered();
        if (entered.getType() == EntityType.VILLAGER && claimOwner(entered) != 0) e.setCancelled(true);
    }

    /** Stops lightning turning a claimed villager into a witch. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent e) {
        if (claimOwner(e.getEntity()) != 0) e.setCancelled(true);
    }

    // ---------- keeping the mount count right ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent e) {
        Entity ent = e.getEntity();
        if (!isMount(ent)) return;
        int owner = locks.owner(ent);
        if (owner != 0) plugin.kingdoms().removeMount(owner, locks.mountId(ent));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent e) {
        // Only causes that really end the mount. Chunk unloads and portal trips keep it (and its claim).
        // PLUGIN removals (BetterHorses /horse despawn) are handled by HorseStorageListener: the horse
        // still exists as a saddle item and keeps counting toward the cap.
        switch (e.getCause()) {
            case DESPAWN, OUT_OF_WORLD, TRANSFORMATION -> { }
            default -> { return; }
        }
        Entity ent = e.getEntity();
        if (!isMount(ent)) return;
        int owner = locks.owner(ent);
        if (owner != 0) plugin.kingdoms().removeMount(owner, locks.mountId(ent));
    }

    /** Foals of two claimed parents from the same kingdom are claimed too, if under the cap. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent e) {
        LivingEntity child = e.getEntity();
        if (!isMount(child)) return;
        int a = locks.owner(e.getMother()), b = locks.owner(e.getFather());
        if (a == 0 || a != b) return;
        Kingdom k = plugin.kingdoms().get(a);
        if (k == null || k.isFalling() || k.mounts.size() >= plugin.cfg().mountCap) return;
        locks.claim(child, k.id, child.getUniqueId());
        plugin.kingdoms().addMount(k, child.getUniqueId());
    }
}
