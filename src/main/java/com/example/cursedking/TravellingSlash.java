package com.example.cursedking;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A server-authoritative slash front that advances through the world over several ticks. */
final class TravellingSlash {
    private static final List<TravellingSlash> ACTIVE = new ArrayList<>();
    private static final double SPEED_PER_TICK = 2.4; // medium travel speed
    private static final double SAMPLE_STEP = 0.45;
    private static final int MAX_AGE = 50;

    private final ServerWorld world;
    private final UUID ownerId;
    private final Vec3d direction;
    private final double range;
    private final double width;
    private final float damage;
    private final boolean breakBlocks;
    private final Set<UUID> hitEntities = new HashSet<>();
    private Vec3d previous;
    private double travelled;
    private int age;

    private TravellingSlash(ServerWorld world, ServerPlayerEntity owner, Vec3d start, Vec3d direction,
                            double range, double width, float damage, boolean breakBlocks) {
        this.world = world;
        this.ownerId = owner.getUuid();
        this.previous = start;
        this.direction = direction.normalize();
        this.range = range;
        this.width = width;
        this.damage = damage;
        this.breakBlocks = breakBlocks;
    }

    static void spawn(ServerWorld world, ServerPlayerEntity owner, Vec3d start, Vec3d direction,
                      double range, double width, float damage, boolean breakBlocks) {
        ACTIVE.add(new TravellingSlash(world, owner, start, direction, range, width, damage, breakBlocks));
    }

    static void tick(MinecraftServer server) {
        Iterator<TravellingSlash> it = ACTIVE.iterator();
        while (it.hasNext()) {
            TravellingSlash slash = it.next();
            ServerPlayerEntity owner = server.getPlayerManager().getPlayer(slash.ownerId);
            if (owner == null || !owner.isAlive() || owner.getWorld() != slash.world
                    || slash.age++ >= MAX_AGE || slash.travelled >= slash.range) {
                it.remove();
                continue;
            }
            double step = Math.min(SPEED_PER_TICK, slash.range - slash.travelled);
            Vec3d next = slash.previous.add(slash.direction.multiply(step));
            slash.processSegment(owner, slash.previous, next);
            slash.previous = next;
            slash.travelled += step;
        }
    }

    private void processSegment(ServerPlayerEntity owner, Vec3d from, Vec3d to) {
        Vec3d delta = to.subtract(from);
        double length = delta.length();
        int samples = Math.max(1, (int) Math.ceil(length / SAMPLE_STEP));
        for (int i = 0; i <= samples; i++) {
            Vec3d point = from.add(delta.multiply(i / (double) samples));
            world.spawnParticles(ParticleTypes.SWEEP_ATTACK, point.x, point.y, point.z, 1, 0, 0, 0, 0);
            world.spawnParticles(ParticleTypes.CRIT, point.x, point.y, point.z, 2, 0.04, 0.04, 0.04, 0.015);
            if (breakBlocks) cutBlock(point);
        }

        double pad = width + 1.0;
        Box area = new Box(Math.min(from.x, to.x) - pad, Math.min(from.y, to.y) - pad,
                Math.min(from.z, to.z) - pad, Math.max(from.x, to.x) + pad,
                Math.max(from.y, to.y) + pad, Math.max(from.z, to.z) + pad);
        DamageSource source = world.getDamageSources().playerAttack(owner);
        for (LivingEntity target : world.getEntitiesByClass(LivingEntity.class, area,
                e -> e != owner && e.isAlive() && !hitEntities.contains(e.getUuid()))) {
            Vec3d center = target.getPos().add(0, target.getHeight() * 0.5, 0);
            Vec3d fromToTarget = center.subtract(from);
            double along = Math.max(0, Math.min(length, fromToTarget.dotProduct(direction)));
            Vec3d closest = from.add(direction.multiply(along));
            if (center.squaredDistanceTo(closest) <= width * width) {
                hitEntities.add(target.getUuid());
                target.timeUntilRegen = 0;
                target.damage(source, damage);
                world.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, center.x, center.y, center.z,
                        8, 0.25, 0.35, 0.25, 0.08);
            }
        }
    }

    /** Breaks only a small, one-block-wide corridor at the moving front. */
    private void cutBlock(Vec3d point) {
        BlockPos pos = BlockPos.ofFloored(point);
        BlockState state = world.getBlockState(pos);
        if (state.isAir() || state.isOf(Blocks.BEDROCK) || state.getHardness(world, pos) < 0) return;
        world.breakBlock(pos, false);
    }
}
