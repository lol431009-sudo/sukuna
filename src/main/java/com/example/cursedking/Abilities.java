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
import net.minecraft.world.RaycastContext;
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
    static final List<FugaProjectile> FUGA_PROJECTILES = new ArrayList<>();
    static final Map<UUID, FugaCharge> FUGA_CHARGES = new HashMap<>();
    static final int FUGA_CHARGE_TICKS = 100;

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
        if (id == 8) { startFugaCharge(p, w); return; }
        if (id == 9) { releaseFugaCharge(p, w); return; }
        long[] ready = READY.computeIfAbsent(p.getUuid(), k -> new long[5]);
        CursedKingConfig.Settings cfg = CursedKingConfig.get();

        // R+G fires one large six-line Dismantle lattice and one normal Cleave.
        if (id == 6) {
            if (now < ready[4]) { msg(p, "Combo cooldown: " + ((ready[4] - now) / 20 + 1) + "s"); return; }
            if (now < ready[0] || now < ready[1]) { msg(p, "Slash or Cleave is still on cooldown"); return; }
            float cost = cfg.horizontal.cost + cfg.vertical.cost + cfg.cleave.cost;
            float energy = ENERGY.getOrDefault(p.getUuid(), cfg.energy.maximum);
            if (energy < cost) { msg(p, "Not enough cursed energy (" + (int) cost + " required)"); return; }
            ENERGY.put(p.getUuid(), energy - cost);
            ready[0] = now + Math.max(cfg.horizontal.cooldownTicks, cfg.vertical.cooldownTicks);
            ready[1] = now + cfg.cleave.cooldownTicks;
            ready[4] = now + cfg.combo.cooldownTicks;
            dismantleGrid(p, w);
            cleave(p, w);
            msg(p, "Dismantle lattice + Cleave!");
            return;
        }
        if (id == 7) return;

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

    /** One large # lattice: three horizontal and three vertical travelling Dismantles. */
    static void dismantleGrid(ServerPlayerEntity p, ServerWorld w) {
        CursedKingConfig.Settings settings = CursedKingConfig.get();
        CursedKingConfig.ComboSettings combo = settings.combo;
        Vec3d dir = p.getRotationVec(1f).normalize();
        Vec3d right = dir.crossProduct(new Vec3d(0, 1, 0));
        if (right.lengthSquared() < 0.0001) right = new Vec3d(1, 0, 0);
        else right = right.normalize();
        Vec3d up = right.crossProduct(dir).normalize();
        Vec3d start = p.getEyePos();
        double spacing = combo.patternSpacing;
        double length = combo.patternSize;
        for (int i = -1; i <= 1; i++)
            spawnConfiguredSlash(p, w, start.add(up.multiply(i * spacing)), dir, false, length);
        for (int i = -1; i <= 1; i++)
            spawnConfiguredSlash(p, w, start.add(right.multiply(i * spacing)), dir, true, length);
    }

    static void spawnConfiguredSlash(ServerPlayerEntity p, ServerWorld w, Vec3d start,
                                     Vec3d dir, boolean vertical, double length) {
        CursedKingConfig.SlashSettings cfg = vertical
                ? CursedKingConfig.get().vertical : CursedKingConfig.get().horizontal;
        CursedKingConfig.Settings settings = CursedKingConfig.get();
        TravellingSlash.spawn(w, p, start, dir, vertical, length, cfg.damage,
                cfg.thickness, cfg.range, settings.cuttingEnabled, settings.cuttingWidth, settings.travelSpeed);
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

    static final class FugaCharge {
        final ServerWorld world;
        final long startedAt;
        boolean fullSoundPlayed;
        FugaCharge(ServerWorld world) { this.world = world; this.startedAt = world.getTime(); }
    }

    static void startFugaCharge(ServerPlayerEntity p, ServerWorld w) {
        if (FUGA_CHARGES.containsKey(p.getUuid())) return;
        CursedKingConfig.FlameSettings cfg = CursedKingConfig.get().flame;
        long[] ready = READY.computeIfAbsent(p.getUuid(), k -> new long[5]);
        if (w.getTime() < ready[2]) { msg(p, "Fuga cooldown: " + ((ready[2] - w.getTime()) / 20 + 1) + "s"); return; }
        if (ENERGY.getOrDefault(p.getUuid(), CursedKingConfig.get().energy.maximum) < cfg.cost) {
            msg(p, "Not enough cursed energy for Fuga"); return;
        }
        FUGA_CHARGES.put(p.getUuid(), new FugaCharge(w));
        msg(p, "FUGA — hold for 5 seconds...");
    }

    static void releaseFugaCharge(ServerPlayerEntity p, ServerWorld w) {
        FugaCharge charge = FUGA_CHARGES.remove(p.getUuid());
        if (charge == null) return;
        long held = w.getTime() - charge.startedAt;
        if (charge.world != w || held < FUGA_CHARGE_TICKS) {
            msg(p, "Fuga cancelled — hold for the full 5 seconds.");
            return;
        }
        CursedKingConfig.FlameSettings cfg = CursedKingConfig.get().flame;
        long[] ready = READY.computeIfAbsent(p.getUuid(), k -> new long[5]);
        float energy = ENERGY.getOrDefault(p.getUuid(), CursedKingConfig.get().energy.maximum);
        if (w.getTime() < ready[2] || energy < cfg.cost) {
            msg(p, "Fuga could not be released: cooldown or cursed energy.");
            return;
        }
        ENERGY.put(p.getUuid(), energy - cfg.cost);
        ready[2] = w.getTime() + cfg.cooldownTicks;
        Vec3d dir = p.getRotationVec(1f).normalize();
        Vec3d start = p.getEyePos().add(dir.multiply(1.1));
        FUGA_PROJECTILES.add(new FugaProjectile(w, p.getUuid(), start, dir, cfg));
        msg(p, "FUGA — RELEASE!");
    }

    static void tickFugaCharges(MinecraftServer server) {
        Iterator<Map.Entry<UUID, FugaCharge>> it = FUGA_CHARGES.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, FugaCharge> entry = it.next();
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey());
            FugaCharge charge = entry.getValue();
            if (player == null || !player.isAlive() || player.getWorld() != charge.world) {
                it.remove();
                continue;
            }
            long held = charge.world.getTime() - charge.startedAt;
            Vec3d hand = player.getEyePos().add(player.getRotationVec(1f).multiply(0.65))
                    .add(0, -0.25, 0);
            double progress = Math.min(1.0, held / (double) FUGA_CHARGE_TICKS);
            double radius = 0.3 + progress * 0.9;
            int count = 12 + (int) (progress * 24);
            for (int i = 0; i < count; i++) {
                double a = held * 0.18 + i * Math.PI * 2 / count;
                double x = hand.x + Math.cos(a) * radius;
                double y = hand.y + Math.sin(a) * radius;
                double z = hand.z + Math.sin(a * 0.7) * radius;
                charge.world.spawnParticles(ParticleTypes.FLAME, x, y, z, 1, 0.015, 0.015, 0.015, 0.002);
                charge.world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, x, y, z, 1, 0.01, 0.01, 0.01, 0.001);
            }
            charge.world.spawnParticles(ParticleTypes.SMOKE, hand.x, hand.y, hand.z, 2, 0.06, 0.06, 0.06, 0.002);
            if (held >= FUGA_CHARGE_TICKS && !charge.fullSoundPlayed) {
                charge.fullSoundPlayed = true;
                charge.world.playSound(null, player.getBlockPos(),
                        net.minecraft.sound.SoundEvents.ITEM_FIRECHARGE_USE,
                        net.minecraft.sound.SoundCategory.PLAYERS, 1.5f, 0.55f);
                msg(player, "FUGA FULLY CHARGED — RELEASE!");
            }
        }
    }

    static void flameArrow(ServerPlayerEntity p, ServerWorld w) {
        CursedKingConfig.FlameSettings cfg = CursedKingConfig.get().flame;
        Vec3d dir = p.getRotationVec(1f).normalize();
        Vec3d start = p.getEyePos().add(dir.multiply(1.1));
        FUGA_PROJECTILES.add(new FugaProjectile(w, p.getUuid(), start, dir, cfg));
        msg(p, "FUGA — charging...");
    }

    /** A short charge followed by a real, visible travelling fire arrow. */
    static final class FugaProjectile {
        final ServerWorld world;
        final UUID owner;
        final Vec3d direction;
        final CursedKingConfig.FlameSettings cfg;
        Vec3d position;
        int chargeTicks;
        double travelled;
        boolean launched;

        FugaProjectile(ServerWorld world, UUID owner, Vec3d position, Vec3d direction,
                       CursedKingConfig.FlameSettings cfg) {
            this.world = world; this.owner = owner; this.position = position;
            this.direction = direction; this.cfg = cfg;
            this.chargeTicks = 0;
            this.launched = true;
        }

        boolean tick(MinecraftServer server) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(owner);
            if (player == null || !player.isAlive() || player.getWorld() != world) return true;

            if (!launched) {
                Vec3d hand = player.getEyePos().add(player.getRotationVec(1f).multiply(0.65))
                        .add(0, -0.25, 0);
                double swirl = (chargeTicks * 0.65);
                for (int i = 0; i < 10; i++) {
                    double a = swirl + i * Math.PI * 2 / 10.0;
                    double radius = 0.25 + (cfg.chargeTicks - chargeTicks) * 0.035;
                    double x = hand.x + Math.cos(a) * radius;
                    double y = hand.y + Math.sin(a) * radius;
                    double z = hand.z + Math.sin(a) * radius;
                    world.spawnParticles(ParticleTypes.FLAME, x, y, z, 1, 0.025, 0.025, 0.025, 0.005);
                    world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, x, y, z, 1, 0.01, 0.01, 0.01, 0.002);
                }
                world.spawnParticles(ParticleTypes.SMOKE, hand.x, hand.y, hand.z, 2, 0.08, 0.08, 0.08, 0.005);
                if (--chargeTicks <= 0) {
                    launched = true;
                    world.playSound(null, player.getBlockPos(), net.minecraft.sound.SoundEvents.ITEM_FIRECHARGE_USE,
                            net.minecraft.sound.SoundCategory.PLAYERS, 2.0f, 0.65f);
                }
                return false;
            }

            double step = Math.max(0.5, cfg.projectileSpeed);
            Vec3d next = position.add(direction.multiply(step));
            HitResult blockHit = world.raycast(new RaycastContext(position, next,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player));
            Vec3d impact = blockHit.getType() == HitResult.Type.MISS ? next : blockHit.getPos();

            Box swept = new Box(Math.min(position.x, next.x) - 0.7, Math.min(position.y, next.y) - 0.7,
                    Math.min(position.z, next.z) - 0.7, Math.max(position.x, next.x) + 0.7,
                    Math.max(position.y, next.y) + 0.7, Math.max(position.z, next.z) + 0.7);
            for (LivingEntity target : world.getEntitiesByClass(LivingEntity.class, swept,
                    e -> e.isAlive() && !e.getUuid().equals(owner))) {
                Vec3d center = target.getPos().add(0, target.getHeight() * 0.5, 0);
                Vec3d segment = next.subtract(position);
                double t = Math.max(0, Math.min(1, center.subtract(position).dotProduct(segment)
                        / Math.max(0.0001, segment.lengthSquared())));
                if (center.squaredDistanceTo(position.add(segment.multiply(t))) <= 1.0) {
                    impact = position.add(segment.multiply(t));
                    break;
                }
            }

            // Dense core, bright flame envelope, and a narrow smoke trail.
            world.spawnParticles(ParticleTypes.FLAME, position.x, position.y, position.z,
                    8, 0.16, 0.16, 0.16, 0.025);
            world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, position.x, position.y, position.z,
                    5, 0.10, 0.10, 0.10, 0.015);
            world.spawnParticles(ParticleTypes.SMOKE, position.x, position.y, position.z,
                    2, 0.07, 0.07, 0.07, 0.01);
            world.spawnParticles(ParticleTypes.FLAME, position.x, position.y, position.z,
                    1, 0.02, 0.02, 0.02, 0.0);

            travelled += position.distanceTo(impact);
            if (blockHit.getType() != HitResult.Type.MISS || !impact.equals(next)
                    || travelled >= cfg.aimRange) {
                explode(player, impact);
                return true;
            }
            position = next;
            return false;
        }

        void explode(ServerPlayerEntity player, Vec3d end) {
            // Tight impact flash and expanding ground-level flame ring; no giant spherical particle cloud.
            world.createExplosion(null, end.x, end.y, end.z, 0f, World.ExplosionSourceType.NONE);
            world.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, end.x, end.y, end.z, 1, 0, 0, 0, 0);
            world.spawnParticles(ParticleTypes.FLAME, end.x, end.y, end.z, 65, 1.8, 0.7, 1.8, 0.08);
            world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, end.x, end.y, end.z, 30, 1.1, 0.5, 1.1, 0.045);
            world.spawnParticles(ParticleTypes.SMOKE, end.x, end.y, end.z, 24, 1.2, 0.5, 1.2, 0.025);
            for (int ring = 0; ring < 2; ring++) {
                double radius = 2.0 + ring * 2.0;
                for (int i = 0; i < 24; i++) {
                    double a = i * Math.PI * 2 / 24.0;
                    double x = end.x + Math.cos(a) * radius;
                    double z = end.z + Math.sin(a) * radius;
                    world.spawnParticles(ParticleTypes.FLAME, x, end.y + 0.15, z, 2, 0.08, 0.08, 0.08, 0.015);
                }
            }
            damageSphere(world, player, end, cfg.damageRadius, cfg.damage);
            BlockPos b = BlockPos.ofFloored(end);
            JOBS.add(new WipeJob(world, b.getX(), b.getY(), b.getZ(),
                    (int) cfg.terrainWipeRadius, false, 0, () -> leaveLava(end, cfg)));
        }

        void leaveLava(Vec3d end, CursedKingConfig.FlameSettings settings) {
            BlockPos center = BlockPos.ofFloored(end);
            int count = Math.max(0, settings.lavaPatchCount);
            for (int i = 0; i < count; i++) {
                double angle = i * 2.399963229728653;
                double radius = 1.0 + (i % 3) * Math.max(0.5, settings.lavaPatchRadius / 3.0);
                int x = center.getX() + (int) Math.round(Math.cos(angle) * radius);
                int z = center.getZ() + (int) Math.round(Math.sin(angle) * radius);
                BlockPos ground = new BlockPos(x, center.getY(), z);
                while (ground.getY() > world.getBottomY() + 1 && world.getBlockState(ground).isAir())
                    ground = ground.down();
                BlockPos lavaPos = ground.up();
                if (world.getBlockState(ground).isSolidBlock(world, ground)
                        && world.getBlockState(lavaPos).isAir()
                        && !isDomainProtected(world, lavaPos)) {
                    world.setBlockState(lavaPos, Blocks.LAVA.getDefaultState(), WipeJob.FLAGS);
                }
            }
        }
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
        tickDomains(server);
        tickFugaCharges(server);
        Iterator<FugaProjectile> fuga = FUGA_PROJECTILES.iterator();
        while (fuga.hasNext()) if (fuga.next().tick(server)) fuga.remove();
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
