package net.empirespierce.kingdoms;

import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One kingdom. Plain data; all mutation goes through KingdomManager so it can save. */
final class Kingdom {
    enum Role { KING, LORD, MEMBER }

    final int id;
    String name;
    UUID king;
    /** Every member, King and Lords included, with the time they joined (insertion order = seniority). */
    final Map<UUID, Long> members = new LinkedHashMap<>();
    /** Concurrent because the async chat thread reads it for the ** prefix. */
    final Set<UUID> lords = ConcurrentHashMap.newKeySet();
    /** Claimed mounts (capped). Villagers are not tracked here: they have no cap. */
    final Set<UUID> mounts = new HashSet<>();
    /** 0 = standing. Otherwise the time the fall started; locks dissolve after the grace period. */
    long fallingSince;

    Kingdom(int id, String name) {
        this.id = id;
        this.name = name;
    }

    boolean isFalling() {
        return fallingSince > 0;
    }

    Role roleOf(UUID player) {
        if (player.equals(king)) return Role.KING;
        if (lords.contains(player)) return Role.LORD;
        return Role.MEMBER;
    }
}
