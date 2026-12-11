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

        final boolean[] comboWasDown = {false};
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                if (comboWasDown[0]) {
                    ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(7));
                    comboWasDown[0] = false;
                }
                return;
            }

            boolean comboDown = keys[0].isPressed() && keys[1].isPressed();
            if (comboDown && !comboWasDown[0]) {
                ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(6)); // start R+G barrage
            } else if (!comboDown && comboWasDown[0]) {
                ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(7)); // stop on release
            }
            comboWasDown[0] = comboDown;

            // Do not fire single-key R or G while the combined barrage is active.
            if (!comboDown) {
                while (keys[0].wasPressed())
                    ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(0));
                while (keys[1].wasPressed())
                    ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(1));
            } else {
                // Drain queued key presses so they do not fire after the combo ends.
                while (keys[0].wasPressed()) { }
                while (keys[1].wasPressed()) { }
            }

            while (keys[2].wasPressed())
                ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(2));
            while (keys[3].wasPressed())
                ClientPlayNetworking.send(new CursedKingMod.AbilityPayload(3));
        });
    }
}
