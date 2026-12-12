package com.example.cursedking;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.particle.DustParticleEffect;
import org.joml.Vector3f;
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

/** A travelling slash with a configurable horizontal or vertical cutting plane. */
final class TravellingSlash {
    private static final List<TravellingSlash> ACTIVE = new ArrayList<>();
    private static final double SAMPLE_STEP = 0.45;
    private static final int MAX_AGE = 100;

    private final ServerWorld world;
    private final UUID ownerId;
    private final Vec3d direction;
    private final Vec3d slashAxis;
    private final Vec3d otherAxis;
    private final boolean vertical;
    private final double range;
    private final double length;
    private final double thickness;
    private final double cuttingWidth;
    private final double speed;
    private final float damage;
    private final boolean breakBlocks;
    private final Set<UUID> hitEntities = new HashSet<>();
    private Vec3d previousCenter;
    private double travelled;
    private int age;

    private TravellingSlash(ServerWorld world, ServerPlayerEntity owner, Vec3d start, Vec3d direction,
                            boolean vertical, double length, float damage, double thickness, double range,
                            boolean breakBlocks, double cuttingWidth, double speed) {
        this.world = world;
        this.ownerId = owner.getUuid();
        this.direction = direction.normalize();
        this.vertical = vertical;
        // Build a slash plane perpendicular to the exact look direction.
        Vec3d right = this.direction.crossProduct(new Vec3d(0, 1, 0));
        if (right.lengthSquared() < 0.0001) right = new Vec3d(1, 0, 0);
        else right = right.normalize();
        if (vertical) {
            Vec3d up = new Vec3d(0, 1, 0);
            this.slashAxis = up.subtract(this.direction.multiply(up.dotProduct(this.direction))).normalize();
        } else {
            this.slashAxis = right;
        }
        this.otherAxis = this.direction.crossProduct(this.slashAxis).normalize();
        this.previousCenter = start;
        this.range = Math.max(1.0, range);
        this.length = Math.max(0.5, length);
        this.damage = damage;
        this.thickness = Math.max(0.1, thickness);
        this.breakBlocks = breakBlocks;
        this.cuttingWidth = Math.max(0, cuttingWidth);
        this.speed = Math.max(0.1, speed);
    }

    static void spawn(ServerWorld world, ServerPlayerEntity owner, Vec3d start, Vec3d direction,
                      boolean vertical, double length, float damage, double thickness, double range,
                      boolean breakBlocks, double cuttingWidth, double speed) {
        ACTIVE.add(new TravellingSlash(world, owner, start, direction, vertical, length, damage,
                thickness, range, breakBlocks, cuttingWidth, speed));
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
            double step = Math.min(slash.speed, slash.range - slash.travelled);
            int substeps = Math.max(1, (int) Math.ceil(step / 0.35));
            Vec3d from = slash.previousCenter;
            for (int i = 1; i <= substeps; i++) {
                Vec3d sample = from.add(slash.direction.multiply(step * i / substeps));
                slash.processFront(owner, sample);
            }
            slash.previousCenter = from.add(slash.direction.multiply(step));
            slash.travelled += step;
        }
    }

    private void processFront(ServerPlayerEntity owner, Vec3d center) {
        int samples = Math.max(1, (int) Math.ceil(length / SAMPLE_STEP));
        for (int i = 0; i <= samples; i++) {
            double across = -length / 2.0 + length * i / samples;
            Vec3d point = center.add(slashAxis.multiply(across));
            world.spawnParticles(new DustParticleEffect(new Vector3f(0.12f, 0.82f, 1.0f), 1.35f),
                    point.x, point.y, point.z, 2, 0.035, 0.035, 0.035, 0.01f);
            world.spawnParticles(ParticleTypes.CRIT, point.x, point.y, point.z, 1, 0.03, 0.03, 0.03, 0.01);
            if (breakBlocks) cutAround(point);
        }

        double pad = length / 2.0 + 2.0;
        Box area = new Box(center.x - pad, center.y - pad, center.z - pad,
                center.x + pad, center.y + pad, center.z + pad);
        DamageSource source = world.getDamageSources().playerAttack(owner);
        for (LivingEntity target : world.getEntitiesByClass(LivingEntity.class, area,
                e -> e != owner && e.isAlive() && !hitEntities.contains(e.getUuid()))) {
            Vec3d targetCenter = target.getPos().add(0, target.getHeight() * 0.5, 0);
            Vec3d offset = targetCenter.subtract(center);
            double forwardDistance = Math.abs(offset.dotProduct(direction));
            double slashDistance = Math.abs(offset.dotProduct(slashAxis));
            double planeDistance = Math.abs(offset.dotProduct(otherAxis));
            // Account for the mob's full body instead of checking only its center.
            double entityPad = Math.max(0.45, Math.max(target.getWidth(), target.getHeight()) * 0.5);
            if (forwardDistance <= thickness / 2.0 + entityPad
                    && slashDistance <= length / 2.0 + entityPad
                    && planeDistance <= thickness / 2.0 + entityPad) {
                hitEntities.add(target.getUuid());
                target.timeUntilRegen = 0;
                target.damage(source, damage);
                world.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, targetCenter.x, targetCenter.y,
                        targetCenter.z, 8, 0.25, 0.35, 0.25, 0.08);
            }
        }
    }

    /** Breaks a configurable small volume around each point along the moving slash line. */
    private void cutAround(Vec3d point) {
        int radius = (int) Math.ceil(cuttingWidth);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = BlockPos.ofFloored(point.x + dx, point.y + dy, point.z + dz);
                    if (Abilities.isDomainProtected(world, pos)) continue;
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir() || state.isOf(Blocks.BEDROCK)
                            || state.getHardness(world, pos) < 0) continue;
                    Vec3d blockCenter = Vec3d.ofCenter(pos);
                    if (blockCenter.squaredDistanceTo(point) > (cuttingWidth + 0.85) * (cuttingWidth + 0.85))
                        continue;
                    world.breakBlock(pos, false);
                }
            }
        }
    }
}
