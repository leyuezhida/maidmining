package com.leyue.maidmining.mining;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** 仅服务端主线程使用。按世界隔离，卸载实体即使没执行 stop 也会超时。 */
public final class MiningClaims {
    private static final Map<ServerLevel, MiningClaims> LEVELS = new WeakHashMap<>();
    private record Lease(UUID owner, long until) {}
    private final Map<BlockPos, Lease> leases = new HashMap<>();
    private long nextCleanup;

    public static MiningClaims in(ServerLevel level) {
        return LEVELS.computeIfAbsent(level, ignored -> new MiningClaims());
    }

    public boolean heldByOther(BlockPos p, UUID id, long now) {
        Lease lease = leases.get(p);
        return lease != null && lease.until() > now && !lease.owner().equals(id);
    }

    public boolean reserve(BlockPos p, UUID id, long now) {
        if (now >= nextCleanup) {
            leases.values().removeIf(l -> l.until() <= now);
            nextCleanup = now + 100;
        }
        if (heldByOther(p, id, now)) return false;
        Lease old = leases.get(p);
        if (old == null || old.until() <= now + 20) leases.put(p.immutable(), new Lease(id, now + 40));
        return true;
    }

    public void release(BlockPos p, UUID id) {
        Lease lease = leases.get(p);
        if (lease != null && lease.owner().equals(id)) leases.remove(p);
    }
}
