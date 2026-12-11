package com.example.cursedking;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public class CursedKingMod implements ModInitializer {
    public record AbilityPayload(int ability) implements CustomPayload {
        public static final Id<AbilityPayload> ID = new Id<>(Identifier.of("cursedking", "ability"));
        public static final PacketCodec<PacketByteBuf, AbilityPayload> CODEC =
                PacketCodec.of((value, buf) -> buf.writeVarInt(value.ability()), buf -> new AbilityPayload(buf.readVarInt()));
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(AbilityPayload.ID, AbilityPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(AbilityPayload.ID, (payload, context) ->
                context.server().execute(() -> Abilities.use(context.player(), payload.ability())));
        ServerTickEvents.END_SERVER_TICK.register(Abilities::tickServer);
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (var player : server.getPlayerManager().getPlayerList())
                if (Abilities.isKing(player)) Abilities.tickKing(player, (int) server.getTicks());
        });
    }
}