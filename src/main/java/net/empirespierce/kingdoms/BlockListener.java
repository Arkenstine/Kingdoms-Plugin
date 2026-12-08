package net.empirespierce.kingdoms;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.EnumSet;
import java.util.List;

/** Every block-side protection. Each handler exits on a single EnumMap lookup when the block isn't lockable. */
final class BlockListener implements Listener {
    private final KingdomsPlugin plugin;
    private final LockService locks;
    private final EnumSet<Material> redstoneSources = EnumSet.noneOf(Material.class);

    BlockListener(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.locks = plugin.locks();
        redstoneSources.addAll(Tag.BUTTONS.getValues());
        redstoneSources.addAll(Tag.PRESSURE_PLATES.getValues());
        redstoneSources.addAll(EnumSet.of(Material.LEVER, Material.REDSTONE_TORCH, Material.REDSTONE_WALL_TORCH,
                Material.REDSTONE_BLOCK, Material.REDSTONE_WIRE, Material.TRIPWIRE_HOOK, Material.OBSERVER,
                Material.TARGET, Material.DAYLIGHT_DETECTOR, Material.LIGHTNING_ROD, Material.REPEATER,
                Material.COMPARATOR));
    }

    // ---------- placing ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        Player p = e.getPlayer();
        Material type = b.getType();

        // No redstone next to someone else's locked door (stops "button on the outside" break-ins).
        if (redstoneSources.contains(type) && lockedDoorNearby(b, p)) {
            deny(p, "You can't place redstone next to another kingdom's door.");
            e.setCancelled(true);
            return;
        }

        LockService.Kind kind = locks.kind(type);
        if (kind == null) return;

        // A chest placed next to another kingdom's chest would join it into one shared double chest.
        if (type == Material.CHEST || type == Material.TRAPPED_CHEST) {
            Block other = LockService.otherHalf(b);
            if (other != null && !locks.canAccess(p, locks.owner(other))) {
                deny(p, "That chest belongs to another kingdom.");
                e.setCancelled(true);
                return;
            }
        }

        Kingdom k = plugin.kingdoms().kingdomOf(p.getUniqueId());
        int id = (k == null || k.isFalling()) ? 0 : k.id;

        // A shulker box carrying the dragon egg is never locked.
        if (id != 0 && plugin.cfg().eggBlockLocked && Tag.SHULKER_BOXES.isTagged(type) && containsEgg(e.getItemInHand())) {
            id = 0;
        }

        if (kind == LockService.Kind.CONTAINER) {
            if (id == 0) return; // new containers start unlocked; nothing to write
            final int lockId = id;
            // The block entity is only fully in the world after the event, so lock it next tick.
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (b.getType() == type) locks.set(b, lockId);
            });
        } else {
            locks.set(b, id); // also clears any stale entry left at this spot
        }
    }

    /** Hopper/chest minecarts placed by a member belong to the kingdom, so it can unload its own chests. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        if (e.getPlayer() == null) return;
        String t = e.getEntityType().name();
        if (!t.equals("MINECART_HOPPER") && !t.equals("HOPPER_MINECART")) return;
        Kingdom k = plugin.kingdoms().kingdomOf(e.getPlayer().getUniqueId());
        if (k != null && !k.isFalling()) locks.set(e.getEntity(), k.id);
    }

    // ---------- breaking ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        Player p = e.getPlayer();

        // Breaking the block under a door would drop the door.
        Block above = b.getRelative(BlockFace.UP);
        if (Tag.DOORS.isTagged(above.getType()) && locks.kind(above.getType()) != null
                && !locks.canAccess(p, locks.owner(above))) {
            deny(p, "That door belongs to another kingdom.");
            e.setCancelled(true);
            return;
        }

        LockService.Kind kind = locks.kind(b.getType());
        if (kind == null) return;
        int owner = locks.owner(b);
        if (owner == 0) {
            locks.clear(b);
            return;
        }
        if (!locks.canAccess(p, owner)) {
            deny(p, "This belongs to " + plugin.kingdomName(owner) + ".");
            e.setCancelled(true);
            return;
        }
        plugin.logBypass(p, owner, "broke " + b.getType() + " at " + fmt(b));
        locks.clear(b);
    }

    // ---------- opening ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (e.useInteractedBlock() == Event.Result.DENY) return;
        Block b = e.getClickedBlock();
        LockService.Kind kind = locks.kind(b.getType());
        if (kind == null || kind == LockService.Kind.STATION) return;
        // Sneaking with a block in hand places against the block instead of opening it.
        if (e.getPlayer().isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;

        int owner = kind == LockService.Kind.CONTAINER ? locks.ownerWithPair(b) : locks.owner(b);
        if (owner == 0) return;
        Player p = e.getPlayer();
        if (!locks.canAccess(p, owner)) {
            e.setUseInteractedBlock(Event.Result.DENY);
            if (e.getHand() == org.bukkit.inventory.EquipmentSlot.HAND) {
                deny(p, "Locked by " + plugin.kingdomName(owner) + ".");
            }
            return;
        }
        if (e.getHand() == org.bukkit.inventory.EquipmentSlot.HAND) {
            plugin.logBypass(p, owner, "opened " + b.getType() + " at " + fmt(b));
        }
    }

    // ---------- pistons ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (movesLocked(e.getBlocks())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (movesLocked(e.getBlocks())) e.setCancelled(true);
    }

    private boolean movesLocked(List<Block> blocks) {
        for (Block b : blocks) {
            if (locks.kind(b.getType()) != null && locks.owner(b) != 0) return true;
            Block above = b.getRelative(BlockFace.UP); // moving a door's support drops the door
            if (Tag.DOORS.isTagged(above.getType()) && locks.kind(above.getType()) != null && locks.owner(above) != 0) {
                return true;
            }
        }
        return false;
    }

    // ---------- explosions and fire (explosions are off server-wide; this is a backstop) ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        stripLocked(e.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        stripLocked(e.blockList());
    }

    private void stripLocked(List<Block> list) {
        if (list.isEmpty()) return;
        list.removeIf(b -> locks.kind(b.getType()) != null && locks.owner(b) != 0);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        Block b = e.getBlock();
        if (locks.kind(b.getType()) != null && locks.owner(b) != 0) e.setCancelled(true);
    }

    // ---------- hoppers ----------

    /**
     * Runs for every hopper transfer on the server, so it is kept minimal: getHolder(false) avoids the
     * block-state snapshot that normally makes hopper events expensive.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent e) {
        Inventory src = e.getSource();
        InventoryType st = src.getType();
        if (st != InventoryType.PLAYER) {
            int owner = locks.owner(src);
            if (owner != 0 && locks.owner(e.getDestination()) != owner) {
                e.setCancelled(true);
                return;
            }
        }
        if (plugin.cfg().eggBlockLocked && containsEgg(e.getItem()) && locks.owner(e.getDestination()) != 0) {
            e.setCancelled(true);
        }
    }

    // ---------- dragon egg ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!plugin.cfg().eggBlockLocked && !plugin.cfg().eggBlockEnder) return;
        HumanEntity who = e.getWhoClicked();
        Inventory top = e.getView().getTopInventory();
        Inventory clicked = e.getClickedInventory();
        if (clicked == null) return;

        boolean intoTop;
        if (clicked == top) {
            ItemStack incoming = e.getCursor();
            if (e.getClick() == ClickType.NUMBER_KEY && e.getHotbarButton() >= 0) {
                incoming = who.getInventory().getItem(e.getHotbarButton());
            } else if (e.getClick() == ClickType.SWAP_OFFHAND) {
                incoming = who.getInventory().getItemInOffHand();
            }
            intoTop = containsEgg(incoming);
        } else {
            intoTop = e.isShiftClick() && containsEgg(e.getCurrentItem());
        }
        if (intoTop && eggForbidden(top)) {
            e.setCancelled(true);
            if (who instanceof Player p) deny(p, "The dragon egg can't be stored here.");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        if (!containsEgg(e.getOldCursor())) return;
        Inventory top = e.getView().getTopInventory();
        int size = top.getSize();
        for (int raw : e.getRawSlots()) {
            if (raw < size) {
                if (eggForbidden(top)) e.setCancelled(true);
                return;
            }
        }
    }

    private boolean eggForbidden(Inventory top) {
        if (top.getType() == InventoryType.ENDER_CHEST) return plugin.cfg().eggBlockEnder;
        return plugin.cfg().eggBlockLocked && locks.owner(top) != 0;
    }

    /** The egg itself, or a shulker box or bundle holding it. Cheap exit for every other item. */
    static boolean containsEgg(ItemStack item) {
        if (item == null) return false;
        Material t = item.getType();
        if (t == Material.DRAGON_EGG) return true;
        boolean shulker = Tag.SHULKER_BOXES.isTagged(t);
        boolean bundle = t.name().endsWith("BUNDLE");
        if (!shulker && !bundle) return false;
        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (shulker && meta instanceof BlockStateMeta bsm && bsm.getBlockState() instanceof ShulkerBox box) {
            for (ItemStack inner : box.getInventory().getContents()) if (containsEgg(inner)) return true;
        } else if (meta instanceof BundleMeta bm) {
            for (ItemStack inner : bm.getItems()) if (containsEgg(inner)) return true;
        }
        return false;
    }

    // ---------- helpers ----------

    private boolean lockedDoorNearby(Block placed, Player p) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++) {
                    Block n = placed.getRelative(dx, dy, dz);
                    if (locks.kind(n.getType()) == LockService.Kind.DOOR && !locks.canAccess(p, locks.owner(n))) {
                        return true;
                    }
                }
        return false;
    }

    private static void deny(Player p, String msg) {
        p.sendActionBar(Component.text(msg, NamedTextColor.RED));
    }

    private static String fmt(Block b) {
        return b.getWorld().getName() + " " + b.getX() + "," + b.getY() + "," + b.getZ();
    }
}
