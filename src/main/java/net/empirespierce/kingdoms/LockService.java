package net.empirespierce.kingdoms;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Chest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;

import java.util.UUID;

/**
 * Where locks live. Nothing is kept in memory and there is no database:
 *  - Containers (tile entities) store the owning kingdom id in their own data, so it moves and saves with the block.
 *  - Doors and workstations have no tile entity, so their lock is a small entry in the chunk's data.
 *  - Claimed mobs store the kingdom id on the entity.
 * A lock is only honoured if that kingdom still exists, so disbanding never has to touch the world.
 */
final class LockService {
    enum Kind { CONTAINER, DOOR, STATION }

    private final KingdomsPlugin plugin;
    final NamespacedKey ownerKey;
    /** Stable mount id. Survives BetterHorses /horse despawn + spawn, where the entity UUID changes. */
    final NamespacedKey mountKey;
    /** On a BetterHorses saddle item: "kingdomId|mountId" of the claimed horse stored inside it. */
    final NamespacedKey storedKey;

    LockService(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.ownerKey = new NamespacedKey(plugin, "owner");
        this.mountKey = new NamespacedKey(plugin, "mount");
        this.storedKey = new NamespacedKey(plugin, "stored");
    }

    /** The mount's stable id; claims made before 1.0.1 fall back to the entity UUID they were saved under. */
    UUID mountId(Entity e) {
        String s = e.getPersistentDataContainer().get(mountKey, PersistentDataType.STRING);
        if (s != null) {
            try {
                return UUID.fromString(s);
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        return e.getUniqueId();
    }

    void claim(Entity e, int kingdomId, UUID mountId) {
        set(e, kingdomId);
        e.getPersistentDataContainer().set(mountKey, PersistentDataType.STRING, mountId.toString());
    }

    void unclaim(Entity e) {
        set(e, 0);
        e.getPersistentDataContainer().remove(mountKey);
    }

    Kind kind(Material m) {
        return plugin.cfg().lockKinds.get(m);
    }

    // ---------- reading ----------

    /** The kingdom id that owns this block (0 = unlocked, or its kingdom no longer exists). */
    int owner(Block b) {
        Kind k = kind(b.getType());
        if (k == null) return 0;
        int id;
        if (k == Kind.CONTAINER) {
            BlockState s = b.getState(false); // live view, no snapshot copy
            id = s instanceof TileState ts ? read(ts.getPersistentDataContainer()) : readChunk(b);
        } else {
            id = readChunk(doorBase(b));
        }
        return plugin.kingdoms().exists(id) ? id : 0;
    }

    /** Owner of an inventory's holder, for hopper and inventory-click checks. Never takes snapshots. */
    int owner(Inventory inv) {
        if (inv instanceof DoubleChestInventory dci) {
            int left = ownerOfHolder(dci.getLeftSide().getHolder(false));
            return left != 0 ? left : ownerOfHolder(dci.getRightSide().getHolder(false));
        }
        return ownerOfHolder(inv.getHolder(false));
    }

    private int ownerOfHolder(InventoryHolder h) {
        int id;
        if (h instanceof TileState ts) {
            id = read(ts.getPersistentDataContainer());
        } else if (h instanceof DoubleChest dc) {
            int l = dc.getLeftSide() instanceof TileState lt ? read(lt.getPersistentDataContainer()) : 0;
            id = l != 0 ? l : (dc.getRightSide() instanceof TileState rt ? read(rt.getPersistentDataContainer()) : 0);
        } else if (h instanceof Entity e) {
            id = read(e.getPersistentDataContainer());
        } else {
            return 0;
        }
        return plugin.kingdoms().exists(id) ? id : 0;
    }

    int owner(PersistentDataHolder holder) {
        int id = read(holder.getPersistentDataContainer());
        return plugin.kingdoms().exists(id) ? id : 0;
    }

    /**
     * Owner for an open/break check on a chest, taking the other half of a double chest into account:
     * if either half is locked to another kingdom, the pair counts as theirs.
     */
    int ownerWithPair(Block b) {
        int own = owner(b);
        Block other = otherHalf(b);
        if (other == null) return own;
        int pair = owner(other);
        return own != 0 ? own : pair;
    }

    boolean canAccess(Player p, int owner) {
        return owner == 0 || plugin.kingdoms().kingdomIdOf(p.getUniqueId()) == owner || plugin.bypassing(p);
    }

    // ---------- writing ----------

    void set(Block b, int kingdomId) {
        Kind k = kind(b.getType());
        if (k == null) return;
        if (k == Kind.CONTAINER) {
            BlockState s = b.getState(); // snapshot so update() marks the block entity for saving
            if (s instanceof TileState ts) {
                if (kingdomId > 0) ts.getPersistentDataContainer().set(ownerKey, PersistentDataType.INTEGER, kingdomId);
                else ts.getPersistentDataContainer().remove(ownerKey);
                ts.update(true, false);
                return;
            }
        }
        writeChunk(doorBase(b), kingdomId);
    }

    void clear(Block b) {
        Kind k = kind(b.getType());
        if (k == null || k == Kind.CONTAINER) return; // container data disappears with the block itself
        writeChunk(doorBase(b), 0);
    }

    void set(PersistentDataHolder holder, int kingdomId) {
        if (kingdomId > 0) holder.getPersistentDataContainer().set(ownerKey, PersistentDataType.INTEGER, kingdomId);
        else holder.getPersistentDataContainer().remove(ownerKey);
    }

    // ---------- helpers ----------

    private int read(PersistentDataContainer pdc) {
        Integer v = pdc.get(ownerKey, PersistentDataType.INTEGER);
        return v == null ? 0 : v;
    }

    private NamespacedKey chunkKey(Block b) {
        // e.g. "l3_-12_15": local x, absolute y, local z. Only built for doors/workstations, never in hot paths.
        return new NamespacedKey(plugin, "l" + (b.getX() & 15) + "_" + b.getY() + "_" + (b.getZ() & 15));
    }

    private int readChunk(Block b) {
        return read(b.getChunk().getPersistentDataContainer(), chunkKey(b));
    }

    private static int read(PersistentDataContainer pdc, NamespacedKey key) {
        Integer v = pdc.get(key, PersistentDataType.INTEGER);
        return v == null ? 0 : v;
    }

    private void writeChunk(Block b, int kingdomId) {
        PersistentDataContainer pdc = b.getChunk().getPersistentDataContainer();
        NamespacedKey key = chunkKey(b);
        if (kingdomId > 0) pdc.set(key, PersistentDataType.INTEGER, kingdomId);
        else pdc.remove(key);
    }

    /** Doors are two blocks tall; the lock lives on the bottom half. */
    static Block doorBase(Block b) {
        if (Tag.DOORS.isTagged(b.getType())) {
            BlockData d = b.getBlockData();
            if (d instanceof Bisected bis && bis.getHalf() == Bisected.Half.TOP) return b.getRelative(BlockFace.DOWN);
        }
        return b;
    }

    /** The other half of a double chest, or null. */
    static Block otherHalf(Block b) {
        if (!(b.getBlockData() instanceof Chest c) || c.getType() == Chest.Type.SINGLE) return null;
        BlockFace f = c.getFacing();
        BlockFace dir = c.getType() == Chest.Type.LEFT ? clockwise(f) : counterClockwise(f);
        return b.getRelative(dir);
    }

    private static BlockFace clockwise(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
    }

    private static BlockFace counterClockwise(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            default -> BlockFace.NORTH;
        };
    }
}
