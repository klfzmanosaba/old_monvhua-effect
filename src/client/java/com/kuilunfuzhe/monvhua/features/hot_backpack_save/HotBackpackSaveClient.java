package com.kuilunfuzhe.monvhua.features.hot_backpack_save;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.kuilunfuzhe.monvhua.network.SafeClientNetworking;
import com.kuilunfuzhe.monvhua.network.hot_backpack_save.HotBackpackPackets;
import icyllis.modernui.core.Core;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public final class HotBackpackSaveClient {
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile HotBackpackState state = new HotBackpackState();
    private static volatile String undoTarget = "";
    private static Screen pendingParent;
    // Keep outstanding edits and items picked up from an archive across screen changes, not across connections.
    private static volatile SlotCursor cursor = new SlotCursor();

    private HotBackpackSaveClient() {
    }

    public static void initialize() {
        ClientPlayNetworking.registerGlobalReceiver(HotBackpackPackets.StateS2C.ID, (packet, context) -> {
            var connection = context.player().connection;
            context.client().execute(() -> {
                if (context.client().getConnection() != connection) {
                    return;
                }
                try {
                    var next = GSON.fromJson(packet.json(), HotBackpackState.class);
                    if (next == null) {
                        next = new HotBackpackState();
                    }
                    next.sanitize();
                    if (next.undoTarget != null) {
                        undoTarget = next.undoTarget;
                    }
                    state = next;
                    HotBackpackSaveFragment.receiveState(cursor, next);
                } catch (Exception ignored) {
                    state = new HotBackpackState();
                }
            });
        });
        ClientPlayNetworking.registerGlobalReceiver(HotBackpackPackets.OperationResultS2C.ID, (packet, context) -> {
            var connection = context.player().connection;
            context.client().execute(() -> {
                if (context.client().getConnection() == connection) {
                    var owner = cursor;
                    Core.postOnUiThread(() -> HotBackpackSaveFragment.receiveOperationResult(owner, packet));
                }
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((connection, client) -> {
            cursor = new SlotCursor();
            state = new HotBackpackState();
            undoTarget = "";
            pendingParent = null;
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (pendingParent != null && client.screen == null) {
                Screen parent = pendingParent;
                pendingParent = null;
                HotBackpackSaveFragment.open(null);
            }
        });
    }

    public static void openAfterWorldFrame(Screen parent) {
        requestState();
        pendingParent = parent;
        Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(null));
    }

    static SlotCursor cursor() {
        return cursor;
    }

    static String undoTarget() {
        return undoTarget;
    }

    static void sendOperation(SlotCursor owner, long id, CustomPacketPayload packet) {
        Minecraft.getInstance().execute(() -> {
            if (owner != cursor || !SafeClientNetworking.send(packet)) {
                var rejected = new HotBackpackPackets.OperationResultS2C(id, false, null);
                Core.postOnUiThread(() -> HotBackpackSaveFragment.receiveOperationResult(owner, rejected));
            }
        });
    }

    static HotBackpackState state() {
        state.sanitize();
        return state;
    }

    static void requestState() {
        if (Minecraft.getInstance().player != null) {
            ClientPlayNetworking.send(new HotBackpackPackets.RequestStateC2S());
        }
    }
}
