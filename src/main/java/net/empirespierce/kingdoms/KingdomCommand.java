package net.empirespierce.kingdoms;

import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class KingdomCommand implements TabExecutor {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]+");
    private static final List<String> SUBS = List.of("help", "create", "invite", "join", "accept", "leave", "kick",
            "promote", "demote", "crown", "disband", "info", "list", "claim", "unclaim", "lock", "unlock", "bounty");
    private static final List<String> ADMIN_SUBS = List.of("bypass", "inspect", "disband", "rename", "reload");

    private final KingdomsPlugin plugin;
    private final KingdomManager km;
    private final LockService locks;

    KingdomCommand(KingdomsPlugin plugin) {
        this.plugin = plugin;
        this.km = plugin.kingdoms();
        this.locks = plugin.locks();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("admin")) return admin(sender, a);
        if (sub.equals("list")) { list(sender); return true; }
        if (sub.equals("info")) { info(sender, a.length > 1 ? a[1] : null); return true; }
        if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }

        switch (sub) {
            case "create" -> create(p, a);
            case "invite" -> invite(p, a);
            case "join", "accept" -> join(p, a);
            case "leave" -> leave(p);
            case "kick" -> kick(p, a);
            case "promote" -> setLord(p, a, true);
            case "demote" -> setLord(p, a, false);
            case "crown" -> crown(p, a);
            case "disband" -> disband(p, a);
            case "claim" -> claim(p, true);
            case "unclaim" -> claim(p, false);
            case "lock" -> lock(p, true);
            case "unlock" -> lock(p, false);
            case "bounty" -> bounty(p, a);
            default -> help(p);
        }
        return true;
    }

    // ---------- membership ----------

    private void create(Player p, String[] a) {
        if (km.kingdomOf(p.getUniqueId()) != null) { err(p, "Leave your kingdom first."); return; }
        if (a.length < 2) { err(p, "Usage: /kingdom create <name>"); return; }
        String name = a[1];
        if (!validName(p, name)) return;
        Kingdom k = km.create(name, p);
        plugin.broadcast("§6" + p.getName() + " has founded the kingdom of " + k.name + ".");
    }

    private void invite(Player p, String[] a) {
        Kingdom k = mine(p);
        if (k == null || !rank(p, k, Kingdom.Role.LORD) || standing(p, k)) return;
        if (a.length < 2) { err(p, "Usage: /kingdom invite <player>"); return; }
        Player t = Bukkit.getPlayerExact(a[1]);
        if (t == null) { err(p, a[1] + " isn't online."); return; }
        if (km.kingdomOf(t.getUniqueId()) != null) { err(p, t.getName() + " is already in a kingdom."); return; }
        km.invite(t.getUniqueId(), k);
        t.sendMessage("§6You've been invited to " + k.name + ". Type §e/kingdom join " + k.name
                + "§6 within " + plugin.cfg().inviteExpireMinutes + " minutes.");
        plugin.tellKingdom(k, "§7" + p.getName() + " invited " + t.getName() + ".");
    }

    private void join(Player p, String[] a) {
        if (km.kingdomOf(p.getUniqueId()) != null) { err(p, "You're already in a kingdom."); return; }
        if (a.length < 2) { err(p, "Usage: /kingdom join <name>"); return; }
        Kingdom k = km.byName(a[1]);
        if (k == null) { err(p, "No kingdom called " + a[1] + "."); return; }
        if (km.inviteOf(p.getUniqueId()) != k.id) { err(p, "You need an invite from " + k.name + "'s King or a Lord."); return; }
        if (k.isFalling()) { err(p, k.name + " is falling and can't take new members."); return; }
        long wait = km.cooldownLeftMillis(p.getUniqueId());
        if (wait > 0) { err(p, "You left a kingdom recently. You can join another in " + hours(wait) + "."); return; }
        km.addMember(k, p.getUniqueId());
        plugin.tellKingdom(k, "§6" + p.getName() + " has joined " + k.name + ".");
    }

    private void leave(Player p) {
        Kingdom k = mine(p);
        if (k == null) return;
        if (p.getUniqueId().equals(k.king)) {
            if (k.members.size() > 1) {
                err(p, "Pass the crown first with /kingdom crown <player>, or disband with /kingdom disband.");
            } else {
                km.dissolve(k);
                plugin.broadcast("§7The kingdom of " + k.name + " has been abandoned. Its locks are gone.");
            }
            return;
        }
        km.removeMember(k, p.getUniqueId(), true);
        p.sendMessage("§7You left " + k.name + ".");
        plugin.tellKingdom(k, "§7" + p.getName() + " has left the kingdom.");
    }

    private void kick(Player p, String[] a) {
        Kingdom k = mine(p);
        if (k == null || !rank(p, k, Kingdom.Role.LORD)) return;
        if (a.length < 2) { err(p, "Usage: /kingdom kick <player>"); return; }
        UUID t = member(k, a[1]);
        if (t == null) { err(p, a[1] + " isn't in your kingdom."); return; }
        if (t.equals(p.getUniqueId())) { err(p, "Use /kingdom leave."); return; }
        Kingdom.Role actor = k.roleOf(p.getUniqueId()), target = k.roleOf(t);
        if (target == Kingdom.Role.KING || (actor == Kingdom.Role.LORD && target != Kingdom.Role.MEMBER)) {
            err(p, "Lords can only kick members."); return;
        }
        String name = km.nameOf(t);
        km.removeMember(k, t, plugin.cfg().cooldownOnKick);
        Player tp = Bukkit.getPlayer(t);
        if (tp != null) tp.sendMessage("§cYou were removed from " + k.name + " by " + p.getName() + ".");
        plugin.tellKingdom(k, "§7" + p.getName() + " kicked " + name + ".");
    }

    private void setLord(Player p, String[] a, boolean promote) {
        Kingdom k = mine(p);
        if (k == null || !rank(p, k, Kingdom.Role.KING)) return;
        if (a.length < 2) { err(p, "Usage: /kingdom " + (promote ? "promote" : "demote") + " <player>"); return; }
        UUID t = member(k, a[1]);
        if (t == null || t.equals(k.king)) { err(p, a[1] + " isn't a member you can " + (promote ? "promote." : "demote.")); return; }
        if (promote == k.lords.contains(t)) { err(p, km.nameOf(t) + (promote ? " is already a Lord." : " isn't a Lord.")); return; }
        km.setLord(k, t, promote);
        plugin.tellKingdom(k, "§6" + km.nameOf(t) + (promote ? " is now a Lord of " : " is no longer a Lord of ") + k.name + ".");
    }

    private void crown(Player p, String[] a) {
        Kingdom k = mine(p);
        if (k == null || !rank(p, k, Kingdom.Role.KING)) return;
        if (a.length < 2) { err(p, "Usage: /kingdom crown <player>"); return; }
        UUID t = member(k, a[1]);
        if (t == null || t.equals(p.getUniqueId())) { err(p, a[1] + " isn't another member of your kingdom."); return; }
        km.crown(k, t);
        plugin.tellKingdom(k, "§6" + km.nameOf(t) + " is now King of " + k.name + ". " + p.getName() + " becomes a Lord.");
    }

    // ---------- disbanding ----------

    private void disband(Player p, String[] a) {
        Kingdom k = mine(p);
        if (k == null || !rank(p, k, Kingdom.Role.KING)) return;
        if (a.length >= 2 && a[1].equalsIgnoreCase("cancel")) {
            if (!k.isFalling()) { err(p, k.name + " isn't falling."); return; }
            km.cancelFall(k);
            plugin.broadcast("§6The kingdom of " + k.name + " stands again.");
            return;
        }
        if (k.isFalling()) {
            p.sendMessage("§7" + k.name + " falls in about " + plugin.hoursLeft(k) + "h. Stop it with §e/kingdom disband cancel");
            return;
        }
        if (a.length < 2 || !a[1].equalsIgnoreCase(k.name)) {
            p.sendMessage("§cThis can't be undone once the grace period ends.");
            p.sendMessage("§7Type §e/kingdom disband " + k.name + "§7 to confirm. " + (k.members.size() == 1
                    ? "You're the only member, so it ends immediately."
                    : "Locks and claims hold for " + plugin.cfg().disbandGraceHours + " hours so members can move out, then dissolve."));
            p.sendMessage("§7During that time you can stop it with §e/kingdom disband cancel§7.");
            return;
        }
        if (k.members.size() == 1) {
            // Only the King: no one needs time to move out, so it ends now and the King is free to join or found another.
            km.dissolve(k);
            plugin.broadcast("§7" + p.getName() + " has disbanded " + k.name + ".");
            return;
        }
        km.startFall(k);
        plugin.broadcast("§7" + p.getName() + " has disbanded " + k.name + ". It falls in "
                + plugin.cfg().disbandGraceHours + " hours.");
        p.sendMessage("§7Changed your mind? §e/kingdom disband cancel");
    }

    // ---------- claims and locks ----------

    private void claim(Player p, boolean claim) {
        Kingdom k = mine(p);
        if (k == null) return;
        if (claim && standing(p, k)) return;
        Entity e = p.getTargetEntity(5);
        if (e == null || !plugin.cfg().claimable.contains(e.getType())) { err(p, "Look at a villager or mount within 5 blocks."); return; }
        int owner = locks.owner(e);
        boolean mount = plugin.cfg().mountTypes.contains(e.getType());
        if (!claim) {
            if (owner != k.id) { err(p, "That isn't claimed by your kingdom."); return; }
            if (mount) km.removeMount(k.id, locks.mountId(e));
            locks.unclaim(e);
            p.sendMessage("§7Unclaimed.");
            return;
        }
        if (owner == k.id) { err(p, "Already claimed by your kingdom."); return; }
        if (owner != 0) { err(p, "Already claimed by " + plugin.kingdomName(owner) + "."); return; }
        if (e instanceof AbstractHorse h && !h.isTamed()) { err(p, "Tame it first."); return; }
        if (mount && k.mounts.size() >= plugin.cfg().mountCap) {
            err(p, k.name + " already has " + plugin.cfg().mountCap + " claimed mounts. Unclaim one first."); return;
        }
        locks.claim(e, k.id, e.getUniqueId());
        if (mount) km.addMount(k, e.getUniqueId());
        p.sendMessage("§aClaimed for " + k.name + (mount ? " (" + k.mounts.size() + "/" + plugin.cfg().mountCap + " mounts)." : "."));
    }

    private void lock(Player p, boolean lock) {
        Kingdom k = mine(p);
        if (k == null) return;
        if (lock && standing(p, k)) return;
        Block b = p.getTargetBlockExact(5);
        if (b == null || locks.kind(b.getType()) == null) { err(p, "Look at a container, door or workstation."); return; }
        int owner = locks.owner(b);
        Block pair = LockService.otherHalf(b);
        if (lock) {
            if (owner == k.id) { err(p, "Already locked to your kingdom."); return; }
            if (owner != 0 || (pair != null && locks.owner(pair) != 0 && locks.owner(pair) != k.id)) {
                err(p, "That belongs to " + plugin.kingdomName(owner != 0 ? owner : locks.owner(pair)) + "."); return;
            }
            locks.set(b, k.id);
            if (pair != null) locks.set(pair, k.id);
            p.sendMessage("§aLocked to " + k.name + ".");
        } else {
            if (owner != k.id) { err(p, "That isn't locked to your kingdom."); return; }
            locks.set(b, 0);
            if (pair != null && locks.owner(pair) == k.id) locks.set(pair, 0);
            p.sendMessage("§7Unlocked. Anyone can open it now.");
        }
    }

    // ---------- NotBounties helper ----------

    /** Fills your NotBounties whitelist (or blacklist) with a whole kingdom, up to NotBounties' own limit. */
    private void bounty(Player p, String[] a) {
        if (!Bukkit.getPluginManager().isPluginEnabled("NotBounties")) { err(p, "NotBounties isn't installed."); return; }
        if (a.length < 3 || !(a[1].equalsIgnoreCase("whitelist") || a[1].equalsIgnoreCase("blacklist"))) {
            err(p, "Usage: /kingdom bounty <whitelist|blacklist> <kingdom>"); return;
        }
        Kingdom t = km.byName(a[2]);
        if (t == null) { err(p, "No kingdom called " + a[2] + "."); return; }
        List<String> names = new ArrayList<>();
        for (UUID m : t.members.keySet()) {
            if (!m.equals(p.getUniqueId())) names.add(km.nameOf(m));
        }
        if (names.isEmpty()) { err(p, "No one else in " + t.name + "."); return; }
        if (names.size() > 10) {
            names = names.subList(0, 10);
            p.sendMessage("§eNotBounties allows 10 names; using the first 10 members of " + t.name + ".");
        }
        String mode = a[1].toLowerCase(Locale.ROOT);
        p.performCommand("bounty whitelist set " + String.join(" ", names));
        p.performCommand("bounty whitelist toggle " + mode);
        p.sendMessage("§7Your bounty " + mode + " is now " + t.name + ".");
    }

    // ---------- info ----------

    private void info(CommandSender s, String name) {
        Kingdom k;
        if (name != null) k = km.byName(name);
        else k = s instanceof Player p ? km.kingdomOf(p.getUniqueId()) : null;
        if (k == null) { s.sendMessage("§cNo such kingdom." + (name == null ? " Try /kingdom list." : "")); return; }
        s.sendMessage("§6§l" + k.name + (k.isFalling() ? " §c(falling, " + plugin.hoursLeft(k) + "h left)" : ""));
        s.sendMessage("§7King: §f" + (k.king == null ? "none" : km.nameOf(k.king)));
        List<String> lords = new ArrayList<>(), members = new ArrayList<>();
        for (UUID m : k.members.keySet()) {
            if (m.equals(k.king)) continue;
            (k.lords.contains(m) ? lords : members).add(km.nameOf(m));
        }
        if (!lords.isEmpty()) s.sendMessage("§7Lords: §f" + String.join(", ", lords));
        s.sendMessage("§7Members (" + k.members.size() + "): §f" + (members.isEmpty() ? "-" : String.join(", ", members)));
        s.sendMessage("§7Claimed mounts: §f" + k.mounts.size() + "/" + plugin.cfg().mountCap);
    }

    private void list(CommandSender s) {
        List<Kingdom> all = new ArrayList<>(km.all());
        if (all.isEmpty()) { s.sendMessage("§7No kingdoms yet. Found one with /kingdom create <name>."); return; }
        all.sort(Comparator.comparingInt((Kingdom k) -> k.members.size()).reversed());
        s.sendMessage("§6Kingdoms (" + all.size() + "):");
        for (Kingdom k : all) {
            s.sendMessage("§f" + k.name + " §7- " + k.members.size() + " members, King "
                    + (k.king == null ? "none" : km.nameOf(k.king)) + (k.isFalling() ? " §c(falling)" : ""));
        }
    }

    private void help(CommandSender s) {
        s.sendMessage("§6Kingdom commands:");
        s.sendMessage("§e/k create <name>§7, §e/k join <name>§7, §e/k leave§7, §e/k info [name]§7, §e/k list");
        s.sendMessage("§e/k claim§7 / §e/k unclaim§7 - look at a villager or mount");
        s.sendMessage("§e/k lock§7 / §e/k unlock§7 - look at a container, door or workstation (new ones lock themselves)");
        s.sendMessage("§7King & Lords: §e/k invite <player>§7, §e/k kick <player>");
        s.sendMessage("§7King: §e/k promote§7/§edemote <player>§7, §e/k crown <player>§7, §e/k disband [cancel]");
        s.sendMessage("§7Bounties: §e/k bounty <whitelist|blacklist> <kingdom>");
    }

    // ---------- admin ----------

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("epkingdoms.admin")) { s.sendMessage("§cNo permission."); return true; }
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "bypass" -> {
                if (s instanceof Player p) {
                    boolean on = plugin.toggleBypass(p);
                    p.sendMessage(on ? "§cBypass ON. Every use on another kingdom's locks is logged." : "§7Bypass off.");
                }
            }
            case "inspect" -> {
                if (!(s instanceof Player p)) return true;
                Entity e = p.getTargetEntity(5);
                if (e != null && plugin.cfg().claimable.contains(e.getType())) {
                    p.sendMessage("§7" + e.getType() + " claimed by: §f" + plugin.kingdomName(locks.owner(e)));
                    return true;
                }
                Block b = p.getTargetBlockExact(5);
                if (b == null || locks.kind(b.getType()) == null) { p.sendMessage("§7Nothing lockable there."); return true; }
                p.sendMessage("§7" + b.getType() + " locked to: §f" + plugin.kingdomName(locks.owner(b)));
                plugin.getLogger().info("[admin] " + p.getName() + " inspected " + b.getType() + " at "
                        + b.getX() + "," + b.getY() + "," + b.getZ());
            }
            case "disband" -> {
                Kingdom k = a.length > 2 ? km.byName(a[2]) : null;
                if (k == null) { s.sendMessage("§cUsage: /kingdom admin disband <kingdom>"); return true; }
                km.dissolve(k);
                plugin.broadcast("§7The kingdom of " + k.name + " has been dissolved by staff.");
                plugin.getLogger().info("[admin] " + s.getName() + " force-disbanded " + k.name);
            }
            case "rename" -> {
                Kingdom k = a.length > 3 ? km.byName(a[2]) : null;
                if (k == null) { s.sendMessage("§cUsage: /kingdom admin rename <kingdom> <new name>"); return true; }
                if (!validName(s, a[3])) return true;
                String old = k.name;
                km.rename(k, a[3]);
                plugin.tellKingdom(k, "§7Staff renamed your kingdom to " + k.name + ".");
                plugin.getLogger().info("[admin] " + s.getName() + " renamed " + old + " -> " + k.name);
                s.sendMessage("§aRenamed.");
            }
            case "reload" -> {
                plugin.reload();
                s.sendMessage("§aEPKingdoms config reloaded.");
            }
            default -> s.sendMessage("§7/kingdom admin <bypass|inspect|disband|rename|reload>");
        }
        return true;
    }

    // ---------- helpers ----------

    private Kingdom mine(Player p) {
        Kingdom k = km.kingdomOf(p.getUniqueId());
        if (k == null) err(p, "You're not in a kingdom. /kingdom create <name> or ask for an invite.");
        return k;
    }

    /** True if the player has at least this role (KING > LORD > MEMBER). Sends an error otherwise. */
    private boolean rank(Player p, Kingdom k, Kingdom.Role needed) {
        Kingdom.Role r = k.roleOf(p.getUniqueId());
        boolean ok = needed == Kingdom.Role.MEMBER
                || r == Kingdom.Role.KING
                || (needed == Kingdom.Role.LORD && r == Kingdom.Role.LORD);
        if (!ok) err(p, needed == Kingdom.Role.KING ? "Only the King can do that." : "Only the King or a Lord can do that.");
        return ok;
    }

    /** Errors and returns true if the kingdom is falling (no new invites, locks or claims). */
    private boolean standing(Player p, Kingdom k) {
        if (!k.isFalling()) return false;
        err(p, k.name + " is falling. The King can stop it with /kingdom disband cancel.");
        return true;
    }

    private UUID member(Kingdom k, String name) {
        for (UUID m : k.members.keySet()) if (km.nameOf(m).equalsIgnoreCase(name)) return m;
        return null;
    }

    private boolean validName(CommandSender s, String name) {
        Settings c = plugin.cfg();
        if (name.length() < c.nameMin || name.length() > c.nameMax || !NAME.matcher(name).matches()) {
            s.sendMessage("§cNames are " + c.nameMin + "-" + c.nameMax + " letters, numbers or _."); return false;
        }
        Kingdom clash = km.byName(name);
        if (clash != null) { s.sendMessage("§cToo close to an existing kingdom: " + clash.name + "."); return false; }
        return true;
    }

    private static void err(CommandSender s, String msg) {
        s.sendMessage("§c" + msg);
    }

    private static String hours(long millis) {
        long h = TimeUnit.MILLISECONDS.toHours(millis), m = TimeUnit.MILLISECONDS.toMinutes(millis) % 60;
        return h > 0 ? h + "h " + m + "m" : m + "m";
    }

    // ---------- tab completion ----------

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String alias, String[] a) {
        List<String> opts;
        if (a.length == 1) {
            opts = new ArrayList<>(SUBS);
            if (s.hasPermission("epkingdoms.admin")) opts.add("admin");
        } else if (a.length == 2) {
            switch (a[0].toLowerCase(Locale.ROOT)) {
                case "invite" -> opts = KingdomsPlugin.onlineNames();
                case "kick", "promote", "demote", "crown" -> opts = ownMembers(s);
                case "join", "accept", "info" -> opts = kingdomNames();
                case "disband" -> opts = List.of("cancel");
                case "bounty" -> opts = List.of("whitelist", "blacklist");
                case "admin" -> opts = s.hasPermission("epkingdoms.admin") ? ADMIN_SUBS : List.of();
                default -> opts = List.of();
            }
        } else if (a.length == 3 && (a[0].equalsIgnoreCase("bounty")
                || (a[0].equalsIgnoreCase("admin") && (a[1].equalsIgnoreCase("disband") || a[1].equalsIgnoreCase("rename"))))) {
            opts = kingdomNames();
        } else {
            return Collections.emptyList();
        }
        String prefix = a[a.length - 1].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String o : opts) if (o.toLowerCase(Locale.ROOT).startsWith(prefix)) out.add(o);
        return out;
    }

    private List<String> ownMembers(CommandSender s) {
        if (!(s instanceof Player p)) return List.of();
        Kingdom k = km.kingdomOf(p.getUniqueId());
        if (k == null) return List.of();
        List<String> out = new ArrayList<>();
        for (UUID m : k.members.keySet()) if (!m.equals(p.getUniqueId())) out.add(km.nameOf(m));
        return out;
    }

    private List<String> kingdomNames() {
        List<String> out = new ArrayList<>();
        for (Kingdom k : km.all()) out.add(k.name);
        return out;
    }
}
