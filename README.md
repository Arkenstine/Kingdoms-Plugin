# EPKingdoms

Kingdoms without land claims, for Empires Pierce III. It replaces Chest Lock and Bolt.

## What it does
- **Kingdoms:** King, unlimited Lords, Members. Chat shows `***Atreides <name>` for the King, `**Atreides <name>` for Lords, `Atreides <name>` for Members, and nothing for players without a kingdom.
- **Auto-locks:** containers, doors, trapdoors, gates and villager workstations lock to the kingdom of whoever places them. Players without a kingdom can't lock anything.
- **Blocked bypasses:** hoppers and hopper minecarts can't pull from another kingdom's containers. Pistons can't move locked blocks or the block under a locked door. Nobody can join a chest onto another kingdom's chest, break the block under a locked door, or place redstone next to another kingdom's door. Explosions and fire skip locked blocks.
- **Claimed villagers and mounts** (`/k claim`): they take no damage (except /kill and the void). Outsiders can't ride, leash, unleash, name-tag or breed them, and can't cut the fence knot holding them. Claimed villagers can't be pushed into boats or minecarts or turned into witches by lightning. Outsiders can still trade with villagers (configurable). Mounts are damageable only while ridden by their own kingdom, plus 10 seconds after dismounting. Cap: 40 mounts per kingdom.
- **Dragon egg:** can't go into a locked container, including inside a shulker box or bundle. A shulker box holding the egg never locks.
- **Disbanding:** `/k disband <name>` starts a 48-hour fall. Locks hold for members during that time, then dissolve. `/k disband cancel` stops it.
- **Inactivity:** if the King is gone 14 days, the crown passes to the longest-serving active Lord, otherwise the longest-serving active Member. If every member is gone 30 days, the kingdom starts falling. All of these times are in `config.yml`.

## Commands (`/kingdom`, `/k`)
| Command | Who |
| --- | --- |
| `create <name>`, `join <name>`, `leave`, `info [name]`, `list` | anyone |
| `claim`, `unclaim` (look at the mob), `lock`, `unlock` (look at the block) | members |
| `invite <player>`, `kick <player>` (Lords can only kick Members) | King, Lords |
| `promote`/`demote <player>`, `crown <player>`, `disband <name>`, `disband cancel` | King |
| `bounty <whitelist\|blacklist> <kingdom>` | anyone (needs NotBounties) |
| `admin bypass\|inspect\|disband\|rename\|reload` | `epkingdoms.admin` |

## Changes in 1.0.1
- BetterHorses: claimed horses keep counting toward the cap while stored as a saddle, and are claimed again when spawned from it.
- Doors and fence gates are no longer locked by default (`locks.doors` in config.yml).

## Performance notes
- There's no database and no lock data in memory. Locks are stored on the blocks and mobs themselves (and in chunk data for doors and workstations), so they save and load with the world.
- Kingdom data is one small `data.yml`. It's saved off the main thread after every change, as an atomic file swap, so a crash can't corrupt it.
- Every event handler returns after one EnumMap or EnumSet lookup when the block or mob isn't protected. The hopper check uses Paper's no-snapshot `getHolder(false)`.
- The only repeating task runs every 5 minutes and walks the kingdom list.

## NotBounties setup
1. Install PlaceholderAPI (the plugin registers `%epk_kingdom%`, `%epk_role%`, `%epk_prefix%`, `%epk_team%`).
2. In NotBounties' config, under its teams / placeholder comparison setting, use `%epk_team%`. Kingdom-mates then can't claim each other's bounties. Players with no kingdom each get a unique value, so two of them don't count as teammates.
3. `/k bounty whitelist <kingdom>` fills your NotBounties whitelist with that kingdom's members, up to NotBounties' 10-name limit. `blacklist` does the reverse.

## Test on the test server before switch day
- [ ] Place a chest as a member, then try to open and break it as an outsider. Repeat for a door, trapdoor, gate and lectern.
- [ ] Hopper under a locked chest, placed by an outsider, should pull nothing. Hopper placed by a member should work.
- [ ] Hopper minecart under a locked chest: the outsider's pulls nothing, the member's works.
- [ ] Pistons pushing or pulling a locked door's support block, and pushing a locked shulker box.
- [ ] Outsider placing a chest next to a locked chest (should be refused), and placing a button next to a locked iron door (should be refused).
- [ ] Claim a horse and a happy ghast. Outsider can't ride or hurt them. Member rides, enemy hits the mount (should take damage). Member gets off, mount stays damageable for 10s, then stops.
- [ ] Claimed villager: outsider can trade but not name-tag or push into a boat. Lightning doesn't turn it into a witch.
- [ ] Dragon egg into a locked chest by click, shift-click, number key, drag, hopper, and inside a shulker box: all refused.
- [ ] BetterHorses: `/horse despawn` a claimed horse. `/k info` should still count it, and the saddle message should say it stays claimed. Then `/horse spawn`: the horse should be claimed again and the count shouldn't go up.
- [ ] Copper golems taking items from a locked copper chest (behaviour unknown, check this).
- [ ] Disband: locks hold, `cancel` works, and after the grace period (set it to 0 for the test) locks are gone.
- [ ] Chat prefix with your chat or Discord plugins installed.
- [ ] Bedrock (Geyser): opening, claiming and riding.
