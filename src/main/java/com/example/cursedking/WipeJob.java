package com.example.cursedking;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

/**
 * Removes blocks over many ticks so huge radii don't freeze the server.
 * Sphere mode: everything within r. Cylinder mode: everything from minY to build limit within r (flatten).
 * Unbreakable blocks (bedrock etc.) are kept. Only loaded chunks are touched.
 */
public final class WipeJob {
    static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE; // no neighbour updates, no drops

    final ServerWorld world;
    final int cx, cy, cz, r, minY;
    final boolean cylinder;
    final Runnable onDone;
    int dx, dz;

    public WipeJob(ServerWorld world, int cx, int cy, int cz, int r, boolean cylinder, int minY, Runnable onDone) {
        this.world = world; this.cx = cx; this.cy = cy; this.cz = cz; this.r = r;
        this.cylinder = cylinder; this.minY = minY; this.onDone = onDone;
        this.dx = -r; this.dz = -r;
    }

    /** @return true when finished. budget = max block lookups this tick. */
    public boolean step(int budget) {
        BlockPos.Mutable m = new BlockPos.Mutable();
        int bottom = world.getBottomY(), top = world.getTopY();
        BlockState air = Blocks.AIR.getDefaultState();
        while (budget > 0) {
            if (dx > r) return true;
            int d2 = dx * dx + dz * dz;
            if (d2 <= r * r) {
                int x = cx + dx, z = cz + dz;
                if (world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
                    int lo, hi;
                    if (cylinder) { lo = Math.max(bottom, minY); hi = top - 1; }
                    else {
                        int h = (int) Math.sqrt(r * r - d2);
                        lo = Math.max(bottom, cy - h); hi = Math.min(top - 1, cy + h);
                    }
                    for (int y = lo; y <= hi; y++) {
                        m.set(x, y, z);
                        BlockState s = world.getBlockState(m);
                        if (!Abilities.isDomainProtected(world, m)
                                && !s.isAir() && s.getHardness(world, m) >= 0)
                            world.setBlockState(m, air, FLAGS);
                    }
                    budget -= Math.max(1, hi - lo + 1);
                } else budget--;
            } else budget--;
            if (++dz > r) { dz = -r; dx++; }
        }
        return false;
    }
}
