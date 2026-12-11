package com.example.cursedking;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.ParticleTypes;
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
    public static final float MAX_ENERGY = 1000f;

    // ability ids: 0 slash barrage, 1 cleave, 2 flame arrow, 3 domain expansion
    static final int[] COST = {150, 50, 250, 600};
    static final int[] COOLDOWN = {100, 10, 60, 1200}; // ticks

    // ---- tweakable numbers ----
    static final int SLASH_RADIUS = 100;
    static final float SLASH_DAMAGE = 300f;
    static final int FLAME_RADIUS = 30;
    static final float FLAME_DAMAGE = 400f;
    static final float CLEAVE_BASE = 60f;      // + 50% of target max health
    static final int DOMAIN_FLATTEN_RADIUS = 200;
    static final int DOMAIN_DOME_RADIUS = 40;
    static final int DOMAIN_TICKS = 200;       // 10 seconds of slashing
    static final float DOMAIN_DAMAGE = 500f;   // every 5 ticks
    static final int BUDGET = 100_000;         // block lookups per tick (lower = less lag, slower wipe)

    static final Map<UUID, Float> ENERGY = new HashMap<>();
    static final Map<UUID, long[]> READY = new HashMap<>();
    static final ArrayDeque<WipeJob> JOBS = new ArrayDeque<>();
    static final List<Domain> DOMAINS = new ArrayList<>();

    static final class Domain {
        final ServerWorld w; final UUID owner; final BlockPos origin;
        List<BlockPos> shell; int ticks = DOMAIN_TICKS;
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
            ENERGY.put(p.getUuid(), MAX_ENERGY);
            msg(p, "The Cursed King awakens.  R Slash | G Cleave | V Flame | B Domain");
        }
    }

    public static void addEnergy(ServerPlayerEntity p, float amt) {
        ENERGY.merge(p.getUuid(), amt, (a, b) -> Math.min(MAX_ENERGY, a + b));
    }

    /** Called every tick for each transformed player. */
    public static void tickKing(ServerPlayerEntity p, int serverTick) {
        addEnergy(p, 1.0f); // 20/sec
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
            int e = (int) ENERGY.getOrDefault(p.getUuid(), MAX_ENERGY).floatValue();
            msg(p, "Cursed Energy " + e + " / " + (int) MAX_ENERGY);
        }
    }

    public static void use(ServerPlayerEntity p, int id) {
        if (id < 0 || id > 3 || !isKing(p)) return;
        ServerWorld w = (ServerWorld) p.getWorld();
        long now = w.getTime();
        long[] ready = READY.computeIfAbsent(p.getUuid(), k -> new long[4]);
        if (now < ready[id]) { msg(p, "Cooldown: " + ((ready[id] - now) / 20 + 1) + "s"); return; }
        float e = ENERGY.getOrDefault(p.getUuid(), MAX_ENERGY);
        if (e < COST[id]) { msg(p, "Not enough cursed energy"); return; }
        if (id == 3 && DOMAINS.stream().anyMatch(d -> d.owner.equals(p.getUuid()))) { msg(p, "Domain already active"); return; }
        ENERGY.put(p.getUuid(), e - COST[id]);
        ready[id] = now + COOLDOWN[id];
        switch (id) {
            case 0 -> slashBarrage(p, w);
            case 1 -> cleave(p, w);
            case 2 -> flameArrow(p, w);
            case 3 -> domain(p, w);
        }
    }

    // ---------------- abilities ----------------

    static void slashBarrage(ServerPlayerEntity p, ServerWorld w) {
        Vec3d c = p.getPos();
        Random rnd = new Random();

        // Large, clearly visible white slash arcs scattered through the attack zone.
        for (int i = 0; i < 22; i++) {
            double a = rnd.nextDouble() * Math.PI * 2;
            double d = 5 + rnd.nextDouble() * 34;
            Vec3d dir = new Vec3d(Math.cos(a), 0, Math.sin(a));
            Vec3d at = c.add(dir.multiply(d)).add(0, rnd.nextDouble() * 12 - 3, 0);
            spawnSlashArc(w, at, dir, 5.0, 3.0);
        }
        // Extra sparks make the slashes stand out at a distance.
        for (int i = 0; i < 260; i++) {
            double a = rnd.nextDouble() * Math.PI * 2, d = 3 + rnd.nextDouble() * 45;
            w.spawnParticles(ParticleTypes.CRIT,
                    c.x + Math.cos(a) * d, c.y + rnd.nextDouble() * 18 - 3,
                    c.z + Math.sin(a) * d, 1, 0.12, 0.12, 0.12, 0.02);
        }
        damageSphere(w, p, c, SLASH_RADIUS, SLASH_DAMAGE);
        BlockPos b = p.getBlockPos();
        JOBS.add(new WipeJob(w, b.getX(), b.getY(), b.getZ(), SLASH_RADIUS, false, 0, null));
    }

    /** Damage only. Never touches blocks. */
    static void cleave(ServerPlayerEntity p, ServerWorld w) {
        Vec3d eye = p.getEyePos(), look = p.getRotationVec(1f);
        DamageSource src = w.getDamageSources().playerAttack(p);
        Box box = p.getBoundingBox().expand(9);
        for (LivingEntity t : w.getEntitiesByClass(LivingEntity.class, box, x -> x != p && x.isAlive())) {
            Vec3d to = t.getPos().add(0, t.getHeight() / 2, 0).subtract(eye);
            if (to.length() <= 9 && to.normalize().dotProduct(look) > 0.5) {
                t.timeUntilRegen = 0;
                t.damage(src, CLEAVE_BASE + t.getMaxHealth() * 0.5f);
            }
        }
        Vec3d f = eye.add(look.multiply(4.0));
        // Three broad arcs give Cleave a visible, anime-style slash instead of a tiny puff.
        spawnSlashArc(w, f, look, 4.8, 2.4);
        spawnSlashArc(w, f.add(0, 0.8, 0), look, 3.8, 1.8);
        spawnSlashArc(w, f.add(0, -0.8, 0), look, 3.8, 1.8);
        w.spawnParticles(ParticleTypes.CRIT, f.x, f.y, f.z, 55, 1.8, 1.2, 1.8, 0.12);
        w.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, f.x, f.y, f.z, 18, 1.4, 1.0, 1.4, 0.1);
    }

    static void flameArrow(ServerPlayerEntity p, ServerWorld w) {
        HitResult hit = p.raycast(150, 1f, false);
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
        w.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, end.x, end.y, end.z, 8, 10, 10, 10, 0);
        w.spawnParticles(ParticleTypes.LAVA, end.x, end.y, end.z, 200, 12, 12, 12, 0);
        damageSphere(w, p, end, FLAME_RADIUS, FLAME_DAMAGE);
        BlockPos b = BlockPos.ofFloored(end);
        // wipes EVERYTHING in range, including black domain blocks
        JOBS.add(new WipeJob(w, b.getX(), b.getY(), b.getZ(), FLAME_RADIUS, false, 0, null));
    }

    static void domain(ServerPlayerEntity p, ServerWorld w) {
        BlockPos o = p.getBlockPos();
        Domain d = new Domain(w, p.getUuid(), o);
        DOMAINS.add(d);
        msg(p, "Domain Expansion: flattening 200 blocks...");
        // 1) flatten everything at/above your feet in a 200 radius cylinder, 2) then raise the dome
        JOBS.add(new WipeJob(w, o.getX(), o.getY(), o.getZ(), DOMAIN_FLATTEN_RADIUS, true, o.getY(), () -> buildShell(d)));
    }

    static void buildShell(Domain d) {
        int R = DOMAIN_DOME_RADIUS;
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
                d.shell.add(m.toImmutable());
            }
        }
    }

    static void tickDomains(MinecraftServer server) {
        Iterator<Domain> it = DOMAINS.iterator();
        while (it.hasNext()) {
            Domain d = it.next();
            if (d.shell == null) continue; // still flattening
            d.ticks--;
            if (d.ticks % 5 == 0) {
                ServerPlayerEntity owner = server.getPlayerManager().getPlayer(d.owner);
                DamageSource src = owner != null ? d.w.getDamageSources().playerAttack(owner) : d.w.getDamageSources().magic();
                Vec3d c = Vec3d.ofCenter(d.origin);
                double R = DOMAIN_DOME_RADIUS;
                Box box = new Box(c.x - R, c.y - 2, c.z - R, c.x + R, c.y + R, c.z + R);
                for (LivingEntity t : d.w.getEntitiesByClass(LivingEntity.class, box,
                        x -> x.isAlive() && !x.getUuid().equals(d.owner) && x.squaredDistanceTo(c) <= R * R)) {
                    t.timeUntilRegen = 0;
                    t.damage(src, DOMAIN_DAMAGE);
                    Vec3d target = new Vec3d(t.getX(), t.getY() + t.getHeight() / 2, t.getZ());
                    spawnSlashArc(d.w, target, target.subtract(c), 2.8, 1.7);
                    d.w.spawnParticles(ParticleTypes.CRIT, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 28, 0.8, 0.8, 0.8, 0.15);
                    d.w.spawnParticles(ParticleTypes.DAMAGE_INDICATOR, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 8, 0.5, 0.5, 0.5, 0.08);
                }
                Random rnd = new Random();
                // Slashes keep flashing around the inside of Malevolent Shrine.
                for (int i = 0; i < 14; i++) {
                    double a = rnd.nextDouble() * Math.PI * 2;
                    double dd = 4 + rnd.nextDouble() * (R * 0.72);
                    Vec3d dir = new Vec3d(-Math.sin(a), 0, Math.cos(a));
                    Vec3d at = c.add(Math.cos(a) * dd, rnd.nextDouble() * 13, Math.sin(a) * dd);
                    spawnSlashArc(d.w, at, dir, 3.4, 2.0);
                }
            }
            if (d.ticks <= 0) {
                for (BlockPos pos : d.shell)
                    if (d.w.getBlockState(pos).isOf(Blocks.BLACK_CONCRETE)) d.w.setBlockState(pos, Blocks.AIR.getDefaultState(), WipeJob.FLAGS);
                it.remove();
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
            w.spawnParticles(ParticleTypes.SWEEP_ATTACK, pos.x, pos.y, pos.z, 1, 0, 0, 0, 0);
            if (i % 2 == 0)
                w.spawnParticles(ParticleTypes.CRIT, pos.x, pos.y, pos.z, 2, 0.08, 0.08, 0.08, 0.015);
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
