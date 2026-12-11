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
        for (int i = 0; i < 400; i++) {
            double a = rnd.nextDouble() * Math.PI * 2, d = 3 + rnd.nextDouble() * 60;
            w.spawnParticles(ParticleTypes.SWEEP_ATTACK, c.x + Math.cos(a) * d, c.y + rnd.nextDouble() * 20 - 5, c.z + Math.sin(a) * d, 1, 0, 0, 0, 0);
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
        Vec3d f = eye.add(look.multiply(2.5));
        w.spawnParticles(ParticleTypes.SWEEP_ATTACK, f.x, f.y, f.z, 4, 1.2, 0.6, 1.2, 0);
        w.spawnParticles(ParticleTypes.CRIT, f.x, f.y, f.z, 25, 1.2, 0.6, 1.2, 0.2);
    }

    static void flameArrow(ServerPlayerEntity p, ServerWorld w) {
        HitResult hit = p.raycast(150, 1f, false);
        Vec3d start = p.getEyePos(), end = hit.getPos();
        Vec3d dir = end.subtract(start);
        double len = dir.length();
        dir = dir.normalize();
        for (double t = 0; t < len; t += 0.6)
            w.spawnParticles(ParticleTypes.FLAME, start.x + dir.x * t, start.y + dir.y * t, start.z + dir.z * t, 2, 0.05, 0.05, 0.05, 0.01);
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
                    d.w.spawnParticles(ParticleTypes.SWEEP_ATTACK, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 6, 0.6, 0.6, 0.6, 0);
                    d.w.spawnParticles(ParticleTypes.CRIT, t.getX(), t.getY() + t.getHeight() / 2, t.getZ(), 20, 0.6, 0.6, 0.6, 0.3);
                }
                Random rnd = new Random();
                for (int i = 0; i < 60; i++) {
                    double a = rnd.nextDouble() * Math.PI * 2, dd = rnd.nextDouble() * R * 0.9;
                    d.w.spawnParticles(ParticleTypes.SWEEP_ATTACK, c.x + Math.cos(a) * dd, c.y + rnd.nextDouble() * 15, c.z + Math.sin(a) * dd, 1, 0, 0, 0, 0);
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
