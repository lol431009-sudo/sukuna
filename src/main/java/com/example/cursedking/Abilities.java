package com.example.cursedking;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.particle.DustParticleEffect;
import org.joml.Vector3f;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;

public final class Abilities {
    public static final String TAG = "cursed_king";
    // Ability ids: 0 slash barrage, 1 cleave, 2 flame arrow, 3 domain expansion.
    static final int BUDGET = 100_000; // block lookups per tick (lower = less lag, slower wipe)

    static final Map<UUID, Float> ENERGY = new HashMap<>();
    static final Map<UUID, long[]> READY = new HashMap<>();
    static final ArrayDeque<WipeJob> JOBS = new ArrayDeque<>();
    static final List<Domain> DOMAINS = new ArrayList<>();
    static final Set<UUID> ACTIVE_COMBOS = new HashSet<>();
    static final Map<UUID, Integer> COMBO_TICKS = new HashMap<>();

    static final class Domain {
        final ServerWorld w; final UUID owner; final BlockPos origin;
        List<BlockPos> shell;
        final Set<BlockPos> shellPositions = new HashSet<>();
        int ageTicks = 0;
        Domain(ServerWorld w, UUID owner, BlockPos origin) { this.w = w; this.owner = owner; this.origin = origin; }
    }

    public static boolean isKing(ServerPlayerEntity p) { return p.getCommandTags().contains(TAG); }

    public static void toggle(ServerPlayerEntity p) {
        if (isKing(p)) {
            p.removeCommandTag(TAG);
            p.removeStatusEffect(StatusEffects.HEALTH_BOOST);
            p.removeStatusEffect(StatusEffects.STRENGTH);
            p.removeStatusEffect(StatusEffects.RESISTANCE);
            p.removeStatusEffect(StatusEffects.SPEED);
            p.removeStatusEffect(StatusEffects.FIRE_RESISTANCE);
            msg(p, "You return to human form.");
        } else {
            p.addCommandTag(TAG);
            ENERGY.put(p.getUuid(), CursedKingConfig.get().energy.maximum);
            msg(p, "The Cursed King awakens.  R Slash | G Cleave | V Flame | B Domain");
        }
    }

    public static void addEnergy(ServerPlayerEntity p, float amt) {
        ENERGY.merge(p.getUuid(), amt, (a, b) -> Math.min(CursedKingConfig.get().energy.maximum, a + b));
    }

    /** Called every tick for each transformed player. */
    public static void tickKing(ServerPlayerEntity p, int serverTick) {
        addEnergy(p, CursedKingConfig.get().energy.passiveRestorationPerTick);
        if (serverTick % 20 == 0) {
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.HEALTH_BOOST, 100, 4, true, false));
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 100, 3, true, false));
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 100, 2, true, false));
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 100, 1, true, false));
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.FIRE_RESISTANCE, 100, 0, true, false));
        }
        if (serverTick % 5 == 0) {
            ServerWorld w = (ServerWorld) p.getWorld();
            w.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, p.getX(), p.getY() + 1, p.getZ(), 2, 0.4, 0.8, 0.4, 0.01);
        }
        if (serverTick % 10 == 0) {
            int e = (int) ENERGY.getOrDefault(p.getUuid(), CursedKingConfig.get().energy.maximum).floatValue();
            msg(p, "Cursed Energy " + e + " / " + (int) CursedKingConfig.get().energy.maximum);
        }
    }

    public static void use(ServerPlayerEntity p, int id) {
        if (!isKing(p) || id < 0 || id > 7) return;
        ServerWorld w = (ServerWorld) p.getWorld();
        long now = w.getTime();
        long[] ready = READY.computeIfAbsent(p.getUuid(), k -> new long[5]);
        CursedKingConfig.Settings cfg = CursedKingConfig.get();

        // Holding R+G starts a sustained combined barrage; releasing either key stops it.
        if (id == 6) {
            if (!ACTIVE_COMBOS.contains(p.getUuid())) {
                if (now < ready[4]) { msg(p, "Combo cooldown: " + ((ready[4] - now) / 20 + 1) + "s"); return; }
                float energy = ENERGY.getOrDefault(p.getUuid(), cfg.energy.maximum);
                if (energy < cfg.combo.activationCost) { msg(p, "Not enough cursed energy"); return; }
                ENERGY.put(p.getUuid(), energy - cfg.combo.activationCost);
                ready[4] = now + cfg.combo.cooldownTicks;
                ACTIVE_COMBOS.add(p.getUuid());
                COMBO_TICKS.put(p.getUuid(), 0);
                msg(p, "Dismantle + Cleave barrage engaged. Activation: " + cfg.combo.activationCost
                        + " | drain: " + cfg.combo.energyDrainPerTick + "/tick.");
            }
            return;
        }
        if (id == 7) {
            ACTIVE_COMBOS.remove(p.getUuid());
            COMBO_TICKS.remove(p.getUuid());
            return;
        }

        // B toggles the currently active domain closed; opening still uses the normal cost/cooldown.
        if (id == 3) {
            Domain active = DOMAINS.stream().filter(d -> d.owner.equals(p.getUuid()) && d.w == w).findFirst().orElse(null);
            if (active != null) {
                closeDomain(active, p, "Malevolent Shrine closed.");
                return;
            }
        }

        // Shift+G: fire the straight-line Dismantle wave and Cleave together.
        if (id == 5) {
            if (now < ready[0] || now < ready[1]) { msg(p, "One of the attacks is still on cooldown"); return; }
            float e = ENERGY.getOrDefault(p.getUuid(), cfg.energy.maximum);
            int combinedCost = (int) (cfg.horizontal.cost + cfg.cleave.cost);
            if (e < combinedCost) { msg(p, "Not enough cursed energy"); return; }
            ENERGY.put(p.getUuid(), e - combinedCost);
            ready[0] = now + cfg.horizontal.cooldownTicks;
            ready[1] = now + cfg.cleave.cooldownTicks;
            slashBarrage(p, w, false);
            cleave(p, w);
            return;
        }

        // Shift+R fires the vertical version; normal R fires the horizontal version.
        boolean verticalSlash = id == 4;
        int ability = verticalSlash ? 0 : id;
        if (now < ready[ability]) { msg(p, "Cooldown: " + ((ready[ability] - now) / 20 + 1) + "s"); return; }
        float e = ENERGY.getOrDefault(p.getUuid(), cfg.energy.maximum);
        float cost = switch (ability) {
            case 0 -> (verticalSlash ? cfg.vertical.cost : cfg.horizontal.cost);
            case 1 -> cfg.cleave.cost;
            case 2 -> cfg.flame.cost;
            case 3 -> cfg.domain.cost;
            default -> 0f;
        };
        int cooldown = switch (ability) {
            case 0 -> (verticalSlash ? cfg.vertical.cooldownTicks : cfg.horizontal.cooldownTicks);
            case 1 -> cfg.cleave.cooldownTicks;
            case 2 -> cfg.flame.cooldownTicks;
            case 3 -> cfg.domain.cooldownTicks;
            default -> 0;
        };
        if (e < cost) { msg(p, "Not enough cursed energy"); return; }
        if (ability == 3 && DOMAINS.stream().anyMatch(d -> d.owner.equals(p.getUuid()))) { msg(p, "Domain already active"); return; }
        ENERGY.put(p.getUuid(), e - cost);
        ready[ability] = now + cooldown;
        switch (ability) {
            case 0 -> slashBarrage(p, w, verticalSlash);
            case 1 -> cleave(p, w);
            case 2 -> flameArrow(p, w);
            case 3 -> domain(p, w);
        }
    }

    // ---------------- abilities ----------------

    /** Sustained R+G combo. Costs energy continuously and emits both attacks repeatedly. */
    static void tickContinuousCombos(MinecraftServer server) {
        Iterator<UUID> it = ACTIVE_COMBOS.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(id);
            if (p == null || !p.isAlive() || !isKing(p)) {
                it.remove();
                COMBO_TICKS.remove(id);
                continue;
            }
            CursedKingConfig.Settings cfg = CursedKingConfig.get();
            float energy = ENERGY.getOrDefault(id, cfg.energy.maximum) - cfg.combo.energyDrainPerTick;
            ENERGY.put(id, Math.max(0f, energy));
            if (energy <= 0f) {
                it.remove();
                COMBO_TICKS.remove(id);
                msg(p, "Cursed energy depleted. Barrage stopped.");
                continue;
            }
            int ticks = COMBO_TICKS.getOrDefault(id, 0) + 1;
            COMBO_TICKS.put(id, ticks);
            if (ticks % Math.max(1, cfg.combo.pulseIntervalTicks) == 0) {
                ServerWorld world = (ServerWorld) p.getWorld();
                // Cycle through horizontal Dismantle, vertical Dismantle, and Cleave.
                int attack = (ticks / Math.max(1, cfg.combo.pulseIntervalTicks) - 1) % 3;
                if (attack == 0) slashBarrage(p, world, false);
                else if (attack == 1) slashBarrage(p, world, true);
                else cleave(p, world);
            }
        }
    }

    static void slashBarrage(ServerPlayerEntity p, ServerWorld w, boolean vertical) {
        // Follow the exact camera/crosshair direction, including pitch.
        Vec3d dir = p.getRotationVec(1f).normalize();
        // Start at eye height so the slash centre travels along the crosshair ray.
        Vec3d start = p.getEyePos();
        CursedKingConfig.SlashSettings cfg = vertical
                ? CursedKingConfig.get().vertical : CursedKingConfig.get().horizontal;
        CursedKingConfig.Settings settings = CursedKingConfig.get();

        TravellingSlash.spawn(w, p, start, dir, vertical, cfg.length, cfg.damage,
                cfg.thickness, cfg.range, settings.cuttingEnabled, settings.cuttingWidth, settings.travelSpeed);
    }

    /** Damage only. Never touches blocks. */
    static void cleave(ServerPlayerEntity p, ServerWorld w) {
        Vec3d eye = p.getEyePos(), look = p.getRotationVec(1f);
        CursedKingConfig.CleaveSettings cfg = CursedKingConfig.get().cleave;
        DamageSource src = w.getDamageSources().playerAttack(p);
        Box box = p.getBoundingBox().expand(cfg.range);
        for (LivingEntity t : w.getEntitiesByClass(LivingEntity.class, box, x -> x != p && x.isAlive())) {
            Vec3d to = t.getPos().add(0, t.getHeight() / 2, 0).subtract(eye);
            if (to.length() <= cfg.range && to.normalize().dotProduct(look) > cfg.aimDot) {
                t.timeUntilRegen = 0;
                t.damage(src, cfg.baseDamage + t.getMaxHealth() * cfg.maxHealthMultiplier);
            }
        }
        Vec3d f = eye.add(look.multiply(4.0));
        // Three broad arcs give Cleave a visible, anime-style slash instead of a tiny puff.
        spawnSlashArc(w, f, look, cfg.visualWidth, cfg.visualHeight);
        spawnSlashArc(w, f.add(0, 0.8, 0), look, cfg.visualWidth * 0.79, cfg.visualHeight * 0.75);
        spawnSlashArc(w, f.add(0, -0.8, 0), look, cfg.visualWidth * 0.79, cfg.visualHeight * 0.75);
        w.spawnParticles(ParticleTypes.CRIT, f.x, f.y, f.z, 55, 1.8, 1.2, 1.8, 0.12);
        w.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, f.x, f.y, f.z, 18, 1.4, 1.0, 1.4, 0.1);
    }

    static void flameArrow(ServerPlayerEntity p, ServerWorld w) {
        CursedKingConfig.FlameSettings cfg = CursedKingConfig.get().flame;
        HitResult hit = p.raycast((float) cfg.aimRange, 1f, false);
        Vec3d start = p.getEyePos(), end = hit.getPos();
        Vec3d dir = end.subtract(start);
        double len = dir.length();
        dir = dir.normalize();
        for (double t = 0; t < len; t += 0.45) {
            double x = start.x + dir.x * t, y = start.y + dir.y * t, z = start.z + dir.z * t;
            w.spawnParticles(ParticleTypes.FLAME, x, y, z, 3, 0.12, 0.12, 0.12, 0.015);
            w.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, x, y, z, 1, 0.04, 0.04, 0.04, 0.005);
        }
        w.createExplosion(null, end.x, end.y, end.z, 0f, World.ExplosionSourceType.NONE); // sound/particles only
        w.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, end.x, end.y, end.z, 8, cfg.visualSpread, cfg.visualSpread, cfg.visualSpread, 0);
        w.spawnParticles(ParticleTypes.LAVA, end.x, end.y, end.z, 200, cfg.visualSpread, cfg.visualSpread, cfg.visualSpread, 0);
        damageSphere(w, p, end, cfg.damageRadius, cfg.damage);
        BlockPos b = BlockPos.ofFloored(end);
        // wipes EVERYTHING in range, including black domain blocks
        JOBS.add(new WipeJob(w, b.getX(), b.getY(), b.getZ(), (int) cfg.terrainWipeRadius, false, 0, null));
    }

    static void domain(ServerPlayerEntity p, ServerWorld w) {
        BlockPos o = p.getBlockPos();
        Domain d = new Domain(w, p.getUuid(), o);
        DOMAINS.add(d);
        msg(p, "Domain Expansion: Malevolent Shrine!");
        // Build only the dome shell. Do not flatten or wipe the surrounding terrain.
        buildShell(d);
    }

    static boolean isDomainProtected(ServerWorld world, BlockPos pos) {
        for (Domain d : DOMAINS) {
            if (d.w == world && d.shellPositions.contains(pos)) return true;
        }
        return false;
    }

    static void buildShell(Domain d) {
        int R = CursedKingConfig.get().domain.domeRadius;
        d.shell = new ArrayList<>();
        BlockState black = Blocks.BLACK_CONCRETE.getDefaultState();
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int dx = -R; dx <= R; dx++) for (int dy = 0; dy <= R; dy++) for (int dz = -R; dz <= R; dz++) {
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > R || dist <= R - 1.5) continue;
            m.set(d.origin.getX() + dx, d.origin.getY() + dy, d.origin.getZ() + dz);
            if (!d.w.getChunkManager().isChunkLoaded(m.getX() >> 4, m.getZ() >> 4)) continue;
            if (d.w.getBlockState(m).isAir()) {
                d.w.setBlockState(m, black, WipeJob.FLAGS);
                BlockPos placed = m.toImmutable();
                d.shell.add(placed);
                d.shellPositions.add(placed);
            }
        }
    }

    static void tickDomains(MinecraftServer server) {
        Iterator<Domain> it = DOMAINS.iterator();
        while (it.hasNext()) {
            Domain d = it.next();
            ServerPlayerEntity owner = server.getPlayerManager().getPlayer(d.owner);
            if (owner == null || owner.getWorld() != d.w) {
                removeDomainShell(d);
                it.remove();
                continue;
            }
            // Duration counts from activation, including the terrain setup.
            CursedKingConfig.DomainSettings cfg = CursedKingConfig.get().domain;
            d.ageTicks++;
            if (d.ageTicks >= Math.max(1, cfg.durationTicks)) {
                removeDomainShell(d);
                it.remove();
                msg(owner, "Malevolent Shrine duration expired.");
                continue;
            }
            float energy = ENERGY.getOrDefault(d.owner, 0f) - cfg.energyDrainPerTick;
            ENERGY.put(d.owner, Math.max(0f, energy));
            if (energy <= 0f) {
                removeDomainShell(d);
                it.remove();
                msg(owner, "Cursed energy depleted. Malevolent Shrine collapsed.");
                continue;
            }
            if (d.shell == null) continue; // still flattening/building

            if (d.w.getTime() % Math.max(1, cfg.damageIntervalTicks) == 0) {
                DamageSource src = d.w.getDamageSources().playerAttack(owner);
                Vec3d c = Vec3d.ofCenter(d.origin);
                double R = cfg.domeRadius;
                Box box = new Box(c.x - R, c.y - 2, c.z - R, c.x + R, c.y + R, c.z + R);
                for (LivingEntity t : d.w.getEntitiesByClass(LivingEntity.class, box,
                        x -> x.isAlive() && !x.getUuid().equals(d.owner) && x.squaredDistanceTo(c) <= R * R)) {
                    t.timeUntilRegen = 0;
                    t.damage(src, cfg.damage);
                    Vec3d target = new Vec3d(t.getX(), t.getY() + t.getHeight() / 2, t.getZ());
                    spawnSlashArc(d.w, target, target.subtract(c), 2.8, 1.7);
                    d.w.spawnParticles(ParticleTypes.CRIT, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 28, 0.8, 0.8, 0.8, 0.15);
                    d.w.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 8, 0.5, 0.5, 0.5, 0.08);
                }
                // Long, straight slash streaks sweep across the shrine instead of a ring of random marks.
                for (int lane = -3; lane <= 3; lane++) {
                    Vec3d laneStart = c.add(lane * 5.0, 2 + Math.abs(lane), -R + 5);
                    Vec3d laneDir = new Vec3d(0, 0, 1);
                    for (double z = 0; z <= R * 2 - 10; z += 6) {
                        Vec3d at = laneStart.add(laneDir.multiply(z));
                        spawnSlashArc(d.w, at, laneDir, 3.2, 1.6);
                    }
                }
            }
        }
    }

    static void closeDomain(Domain d, ServerPlayerEntity owner, String message) {
        removeDomainShell(d);
        DOMAINS.remove(d);
        if (owner != null) msg(owner, message);
    }

    static void removeDomainShell(Domain d) {
        if (d.shell == null) return;
        for (BlockPos pos : d.shell)
            if (d.w.getBlockState(pos).isOf(Blocks.BLACK_CONCRETE))
                d.w.setBlockState(pos, Blocks.AIR.getDefaultState(), WipeJob.FLAGS);
        d.shellPositions.clear();
    }

    static void tickServer(MinecraftServer server) {
        tickContinuousCombos(server);
        tickDomains(server);
        TravellingSlash.tick(server);
        Iterator<WipeJob> jobs = JOBS.iterator();
        while (jobs.hasNext()) {
            WipeJob job = jobs.next();
            if (job.step(BUDGET)) {
                jobs.remove();
                if (job.onDone != null) job.onDone.run();
            }
        }
    }

    // ---------------- helpers ----------------

    /** Draws a broad curved sword-sweep arc from individual vanilla particles. */
    static void spawnSlashArc(ServerWorld w, Vec3d center, Vec3d forward, double halfWidth, double height) {
        Vec3d flat = new Vec3d(forward.x, 0, forward.z);
        if (flat.lengthSquared() < 0.0001) flat = new Vec3d(0, 0, 1);
        else flat = flat.normalize();
        Vec3d right = new Vec3d(-flat.z, 0, flat.x);
        for (int i = 0; i <= 16; i++) {
            double t = -1.0 + i / 8.0;
            Vec3d pos = center.add(right.multiply(t * halfWidth)).add(0, height * (1.0 - t * t), 0);
            w.spawnParticles(new DustParticleEffect(new Vector3f(1.0f, 0.08f, 0.12f), 1.5f),
                    pos.x, pos.y, pos.z, 2, 0.035, 0.035, 0.035, 0.01f);
            if (i % 2 == 0)
                w.spawnParticles(ParticleTypes.CRIT, pos.x, pos.y, pos.z, 1, 0.05, 0.05, 0.05, 0.01);
        }
    }

    static void damageLine(ServerWorld w, ServerPlayerEntity p, Vec3d start, Vec3d dir, double length, double halfWidth, float dmg) {
        Vec3d end = start.add(dir.multiply(length));
        Box box = new Box(Math.min(start.x, end.x) - halfWidth, Math.min(start.y, end.y) - 5,
                Math.min(start.z, end.z) - halfWidth, Math.max(start.x, end.x) + halfWidth,
                Math.max(start.y, end.y) + 5, Math.max(start.z, end.z) + halfWidth);
        DamageSource src = w.getDamageSources().playerAttack(p);
        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, box, x -> x != p && x.isAlive())) {
            Vec3d target = e.getPos().add(0, e.getHeight() / 2, 0).subtract(start);
            double along = target.dotProduct(dir);
            if (along < 0 || along > length) continue;
            Vec3d closest = start.add(dir.multiply(along));
            if (target.subtract(dir.multiply(along)).lengthSquared() <= halfWidth * halfWidth + 25) {
                e.timeUntilRegen = 0;
                e.damage(src, dmg);
            }
        }
    }

    static void damageSphere(ServerWorld w, ServerPlayerEntity p, Vec3d c, double r, float dmg) {
        Box box = new Box(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
        DamageSource src = w.getDamageSources().playerAttack(p);
        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, box, x -> x != p && x.isAlive() && x.squaredDistanceTo(c) <= r * r)) {
            e.timeUntilRegen = 0;
            e.damage(src, dmg);
        }
    }

    static void msg(ServerPlayerEntity p, String s) { p.sendMessage(Text.literal(s), true); }
}
