package com.example.cursedking;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityCombatEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.Rarity;

public class CursedKingMod implements ModInitializer {
    public static final String MOD_ID = "cursedking";

    public static final Item CURSED_FINGER = Registry.register(Registries.ITEM,
            Identifier.of(MOD_ID, "cursed_finger"),
            new CursedFingerItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

    /** Client -> server: which ability key was pressed (0..3). */
    public record AbilityPayload(int ability) implements CustomPayload {
        public static final Id<AbilityPayload> ID = new Id<>(Identifier.of(MOD_ID, "ability"));
        public static final PacketCodec<RegistryByteBuf, AbilityPayload> CODEC =
                PacketCodecs.VAR_INT.xmap(AbilityPayload::new, AbilityPayload::ability).cast();
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(AbilityPayload.ID, AbilityPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(AbilityPayload.ID,
                (payload, context) -> Abilities.use(context.player(), payload.ability()));

        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(e -> e.add(CURSED_FINGER));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            // run queued block wipes one job at a time
            WipeJob job = Abilities.JOBS.peek();
            if (job != null && job.step(Abilities.BUDGET)) {
                Abilities.JOBS.poll();
                if (job.onDone != null) job.onDone.run();
            }
            Abilities.tickDomains(server);
            Abilities.tickContinuousCombos(server);
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList())
                if (Abilities.isKing(p)) Abilities.tickKing(p, server.getTicks());
        });

        // reverse-heal + energy on kills
        ServerEntityCombatEvents.AFTER_KILLED_OTHER_ENTITY.register((world, entity, killed) -> {
            if (entity instanceof ServerPlayerEntity p && Abilities.isKing(p)) {
                p.heal(4f);
                Abilities.addEnergy(p, 50f);
            }
        });

        // no fall damage while transformed (the craters are deep)
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !(entity instanceof ServerPlayerEntity p && Abilities.isKing(p) && source.isOf(DamageTypes.FALL)));
    }
}
