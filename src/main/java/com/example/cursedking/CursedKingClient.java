package com.example.cursedking;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public class CursedKingClient implements ClientModInitializer {
    private static final String CATEGORY = "key.categories.cursedking";

    @Override
    public void onInitializeClient() {
        int[] codes = {GLFW.GLFW_KEY_R, GLFW.GLFW_KEY_G, GLFW.GLFW_KEY_V, GLFW.GLFW_KEY_B};
        String[] names = {"slash", "cleave", "flame", "domain"};
        KeyBinding[] keys = new KeyBinding[4];
        for (int i = 0; i < 4; i++)
            keys[i] = KeyBindingHelper.registerKeyBinding(
                    new KeyBinding("key.cursedking." + names[i], InputUtil.Type.KEYSYM, codes[i], CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            for (int i = 0; i < 4; i++)
                while (keys[i].wasPressed())
                    ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(i));
        });
    }
}
