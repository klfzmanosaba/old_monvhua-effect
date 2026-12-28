package com.kuilunfuzhe.monvhua.features.hot_backpack_save;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.kuilunfuzhe.monvhua.MonvhuaMod;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.ArchiveRestore.Change;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.ArchiveRestore.Failure;
import com.kuilunfuzhe.monvhua.features.witchcraft.WitchRole;
import com.kuilunfuzhe.monvhua.network.hot_backpack_save.HotBackpackPackets;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.scores.Objective;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

public final class HotBackpackSaveFeature {
    private static final String SPECIAL_SAVE_TAG = "save_backpack";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    static final int INVENTORY_SLOT_COUNT = 41;
    private static final int MAX_HISTORY_PER_PLAYER = 48;
    private static final String UNDOABLE_REASON_PREFIX = "undoable:";
    private static final String LIVE_SLOT_REASON = "edit-own-slot:";
    private static final Set<String> ROLE_TAGS = new LinkedHashSet<>();
    // A persisted slot pre-image is usable only while its confirmed cursor transition belongs to this connection.
    private static final Map<ServerGamePacketListenerImpl, UUID> SLOT_CURSORS = new IdentityHashMap<>();
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withLocale(Locale.ROOT)
            .withZone(ZoneId.systemDefault());

    private static boolean initialized;

    static {
        for (WitchRole role : WitchRole.values()) {
            ROLE_TAGS.add(role.id);
        }
    }

    private HotBackpackSaveFeature() {
    }

    public static void initialize() {
        if (initialized) {
            return;
        }
        initialized = true;
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SLOT_CURSORS.remove(handler));
        // The networking JOIN callback fires before PlayerList registers this exact player.
        ServerPlayerEvents.JOIN.register(player -> request(player, store -> {
            var server = player.getServer();
            String id = player.getUUID().toString();
            boolean undo = store.pendingUndo.contains(id);
            Snapshot pending = undo ? store.undoFor(id) : store.pendingApply.get(id);
            if (pending != null) {
                var changes = plan(server, store, player, pending, undo);
                if (changes.isEmpty()) {
                    store.pendingApply.remove(id);
                }
                save(server, store, changes);
                String result = changes.isEmpty() ? "§e已与待应用存档一致，未更改撤回记录"
                        : undo ? "§a已撤回离线期间指定的操作" : "§a已应用离线期间等待的玩家存档";
                player.sendSystemMessage(Component.literal(result));
            }
            syncTo(player, store);
        }));
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, damageAmount) -> {
            if (!(entity instanceof ServerPlayer player) || !hasSpecialSaveTag(player) || player.getServer() == null) {
                return true;
            }
            request(player, store -> {
                Snapshot death = capture(player, "tag-death-save");
                death.effects.clear();
                death.health = 1.0F;
                addSnapshot(store, player, death);
                save(player.getServer(), store, List.of());
                player.displayClientMessage(Component.literal("已自动保存死亡前状态，已在原地复活。"), true);
            });
            player.removeAllEffects();
            player.setHealth(1.0F);
            return false;
        });
        registerReceivers();
    }

    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher, Object registryAccess, Object environment) {
        dispatcher.register(Commands.literal("monvhua-player-archive-save_玩家存档保存")
                .requires(source -> source.hasPermission(2))
                .executes(context -> saveSpecialPlayersCommand(context.getSource())));
        dispatcher.register(Commands.literal("monvhua-archive")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("save")
                        .then(Commands.argument("tag", StringArgumentType.word())
                                .executes(context -> saveTaggedPlayers(context.getSource(), StringArgumentType.getString(context, "tag")))))
                .then(Commands.literal("apply")
                        .then(Commands.argument("tag", StringArgumentType.word())
                                .executes(context -> applyTaggedPlayers(context.getSource(), StringArgumentType.getString(context, "tag"), null))
                                .then(Commands.argument("timestamp", LongArgumentType.longArg(0))
                                        .suggests(HotBackpackSaveFeature::suggestBatchTimestamps)
                                        .executes(context -> applyTaggedPlayers(context.getSource(), StringArgumentType.getString(context, "tag"), LongArgumentType.getLong(context, "timestamp")))))));
    }

    private static CompletableFuture<Suggestions> suggestBatchTimestamps(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        String tag;
        try {
            tag = StringArgumentType.getString(context, "tag");
        } catch (IllegalArgumentException ignored) {
            return builder.buildFuture();
        }
        Store store;
        try {
            store = read(path(context.getSource().getServer()));
        } catch (IOException | JsonParseException | NumberFormatException | Failure e) {
            MonvhuaMod.LOGGER.warn("Cannot read player archives for timestamp suggestions", e);
            return builder.buildFuture();
        }
        Set<Long> timestamps = new java.util.TreeSet<>(Comparator.reverseOrder());
        String reason = "tag-batch:" + tag;
        for (PlayerRecord record : store.records.values()) {
            for (Snapshot snapshot : record.history) {
                if (snapshot != null && reason.equals(snapshot.reason)) {
                    timestamps.add(snapshot.timestamp);
                }
            }
        }
        for (Long timestamp : timestamps) {
            builder.suggest(String.valueOf(timestamp), Component.literal(TIME_FORMAT.format(Instant.ofEpochMilli(timestamp))));
        }
        return builder.buildFuture();
    }

    private static int saveTaggedPlayers(CommandSourceStack source, String tag) {
        MinecraftServer server = source.getServer();
        return run(server, source::sendFailure, store -> {
            long timestamp = System.currentTimeMillis();
            int count = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.getTags().contains(tag)) {
                    Snapshot snapshot = capture(player, "tag-batch:" + tag);
                    snapshot.timestamp = timestamp;
                    addSnapshot(store, player, snapshot);
                    count++;
                }
            }
            store.guardedApply.put(tag, false);
            save(server, store, List.of());
            int saved = count;
            source.sendSuccess(() -> Component.literal("已为标签 " + tag + " 保存 " + saved + " 名玩家，批次时间戳：" + timestamp), true);
            return count;
        });
    }

    private static int applyTaggedPlayers(CommandSourceStack source, String tag, Long requestedTimestamp) {
        MinecraftServer server = source.getServer();
        return run(server, source::sendFailure, store -> {
            boolean explicit = requestedTimestamp != null;
            if (!explicit && Boolean.TRUE.equals(store.guardedApply.get(tag))) {
                throw new Failure("该标签的无时间戳覆盖已被保护；请明确输入时间戳，或先重新备份。");
            }
            long timestamp = explicit ? requestedTimestamp : latestBatchTimestamp(store, tag);
            if (timestamp < 0) {
                throw new Failure("没有找到标签 " + tag + " 的批次存档。");
            }
            var changes = new ArrayList<Change>();
            int count = 0;
            int skipped = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!player.getTags().contains(tag)) {
                    continue;
                }
                Snapshot data = findBatchSnapshot(store, player.getUUID(), timestamp, tag);
                if (data == null) {
                    skipped++;
                    continue;
                }
                var planned = plan(server, store, player, data, false);
                if (planned.isEmpty()) {
                    skipped++;
                    continue;
                }
                changes.addAll(planned);
                count++;
            }
            if (changes.isEmpty()) {
                throw new Failure("当前在线玩家中没有需要应用该批次的目标");
            }
            store.guardedApply.put(tag, !explicit);
            save(server, store, changes);
            syncAll(server, store, null, null);
            int applied = count;
            int ignored = skipped;
            source.sendSuccess(() -> Component.literal("批量恢复完成：应用 " + applied + " 人，忽略缺少存档或状态相同的玩家 " + ignored + " 人。"), true);
            return applied;
        });
    }

    static long latestBatchTimestamp(Store store, String tag) {
        long latest = -1L;
        String reason = "tag-batch:" + tag;
        for (PlayerRecord record : store.records.values()) {
            for (Snapshot snapshot : record.history) {
                if (snapshot != null && reason.equals(snapshot.reason)) {
                    latest = Math.max(latest, snapshot.timestamp);
                }
            }
        }
        return latest;
    }

    private static int saveSpecialPlayersCommand(CommandSourceStack source) {
        var server = source.getServer();
        return run(server, source::sendFailure, store -> {
            int count = savePlayers(server, store, true);
            source.sendSuccess(() -> Component.literal("§a已保存 " + count + " 个 save_backpack 玩家存档"), true);
            return count;
        });
    }

    // Each request owns a private working copy. Failed saves must never leak into a later request or logout.
    private static int run(MinecraftServer server, Consumer<Component> reject, ToIntFunction<Store> operation) {
        try {
            return operation.applyAsInt(read(path(server)));
        } catch (Failure e) {
            reject.accept(Component.literal("§c玩家存档操作失败：" + e.getMessage()));
            if (e.getCause() != null) {
                MonvhuaMod.LOGGER.error("Player archive operation failed", e);
            }
        } catch (IOException | JsonParseException | NumberFormatException e) {
            reject.accept(Component.literal("§c无法读取玩家存档，请检查服务端文件"));
            MonvhuaMod.LOGGER.error("Cannot read player archives", e);
        }
        return 0;
    }

    private static boolean request(ServerPlayer actor, Consumer<Store> operation) {
        var server = actor.getServer();
        if (server == null || server.getPlayerList().getPlayer(actor.getUUID()) != actor) {
            return false;
        }
        return run(server, actor::sendSystemMessage, store -> {
            operation.accept(store);
            return 1;
        }) == 1;
    }

    private static void registerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.RequestStateC2S.ID, (packet, context) ->
                request(context.player(), store -> syncTo(context.player(), store)));
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.SaveSpecialPlayersC2S.ID, (packet, context) ->
                saveFromPanel(context.player(), true));
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.SaveAllPlayersC2S.ID, (packet, context) ->
                saveFromPanel(context.player(), false));
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.ApplySnapshotC2S.ID, (packet, context) -> {
            if (canManage(context.player())) {
                applySnapshot(context.player(), packet.preview(), packet.targetUuid());
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.ApplySnapshotToSelfC2S.ID, (packet, context) ->
                applySnapshot(context.player(), packet.preview(), context.player().getUUID()));
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.UndoApplyC2S.ID, (packet, context) -> {
            var actor = context.player();
            boolean accepted = (canManage(actor) || actor.getUUID().equals(packet.targetUuid()))
                    && request(actor, store -> {
                        UUID token = undo(actor, store, packet);
                        sendResult(actor, packet.id(), true, token);
                    });
            if (!accepted) {
                sendResult(actor, packet.id(), false, null);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(HotBackpackPackets.EditSlotC2S.ID, (packet, context) -> {
            var actor = context.player();
            boolean accepted = canManage(actor) && request(actor, store -> {
                UUID token = null;
                if (packet.preview() == null) {
                    token = editOwnSlot(store, actor, packet);
                } else {
                    editSnapshotSlot(store, actor, packet);
                }
                sendResult(actor, packet.id(), true, token);
            });
            if (!accepted) {
                sendResult(actor, packet.id(), false, null);
            }
        });
    }

    private static void sendResult(ServerPlayer player, long id, boolean accepted, UUID token) {
        // Inventory and archive synchronization precede acknowledgment of a successful transaction.
        ServerPlayNetworking.send(player, new HotBackpackPackets.OperationResultS2C(id, accepted, token));
    }

    private static boolean canManage(ServerPlayer player) {
        return player.hasPermissions(2) || player.isCreative();
    }

    private static void saveFromPanel(ServerPlayer player, boolean special) {
        if (!canManage(player)) {
            return;
        }
        request(player, store -> {
            var server = player.getServer();
            int count = savePlayers(server, store, special);
            String label = special ? "save_backpack 玩家" : "当前在线玩家";
            player.displayClientMessage(Component.literal("§a已保存 " + count + " 个" + label + "存档"), true);
            syncAll(server, store, null, null);
        });
    }

    private static int savePlayers(MinecraftServer server, Store store, boolean special) {
        int count = 0;
        for (var player : server.getPlayerList().getPlayers()) {
            if (!special || hasSpecialSaveTag(player)) {
                addSnapshot(store, player, capture(player, special ? "special-tag-save" : "all-player-save"));
                count++;
            }
        }
        if (special) {
            store.guardedApply.put(SPECIAL_SAVE_TAG, false);
        }
        save(server, store, List.of());
        return count;
    }

    private static boolean hasSpecialSaveTag(ServerPlayer player) {
        return player.getTags().contains(SPECIAL_SAVE_TAG);
    }

    private static void addSnapshot(Store store, ServerPlayer player, Snapshot snapshot) {
        PlayerRecord record = store.records.computeIfAbsent(player.getUUID().toString(), ignored -> new PlayerRecord());
        record.uuid = player.getUUID().toString();
        record.name = player.getName().getString();
        record.roleTag = snapshot.roleTag;
        record.online = true;
        snapshot.uuid = record.uuid;
        snapshot.name = record.name;
        snapshot.roleTag = record.roleTag;
        snapshot.archiveId = UUID.randomUUID();
        record.history.add(0, snapshot);
        record.history.sort(Comparator.comparingLong((Snapshot s) -> s.timestamp).reversed());
        while (record.history.size() > MAX_HISTORY_PER_PLAYER) {
            record.history.remove(record.history.size() - 1);
        }
    }

    private static Snapshot capture(ServerPlayer player, String reason) {
        Snapshot snapshot = new Snapshot();
        snapshot.uuid = player.getUUID().toString();
        snapshot.name = player.getName().getString();
        snapshot.timestamp = System.currentTimeMillis();
        snapshot.reason = reason;
        snapshot.roleTag = firstRoleTag(player);
        var ops = player.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (int i = 0; i < INVENTORY_SLOT_COUNT; i++) {
            var item = slotStack(player, i);
            snapshot.items.add(item.isEmpty() ? "" : ItemStack.CODEC.encodeStart(ops, item)
                    .getOrThrow(error -> new Failure("背包物品无法保存")).toString());
        }
        snapshot.tags = new ArrayList<>(player.getTags());
        snapshot.scoreboard = ArchiveRestore.captureScores(player.getScoreboard(), player);
        snapshot.effects = statusEffects(player);
        snapshot.health = player.getHealth();
        snapshot.absorption = player.getAbsorptionAmount();
        snapshot.food = player.getFoodData().getFoodLevel();
        snapshot.saturation = player.getFoodData().getSaturationLevel();
        snapshot.experienceLevel = player.experienceLevel;
        snapshot.experienceProgress = player.experienceProgress;
        snapshot.totalExperience = player.totalExperience;
        snapshot.selectedSlot = player.getInventory().getSelectedSlot();
        snapshot.gameMode = player.gameMode.getGameModeForPlayer().name();
        snapshot.dimension = player.level().dimension().location().toString();
        snapshot.x = player.getX();
        snapshot.y = player.getY();
        snapshot.z = player.getZ();
        snapshot.yaw = player.getYRot();
        snapshot.pitch = player.getXRot();
        return snapshot;
    }

    private static ItemStack slotStack(ServerPlayer player, int slot) {
        if (slot >= 0 && slot < 36) {
            return player.getInventory().getItem(slot);
        }
        return switch (slot) {
            case 36 -> player.getItemBySlot(EquipmentSlot.FEET);
            case 37 -> player.getItemBySlot(EquipmentSlot.LEGS);
            case 38 -> player.getItemBySlot(EquipmentSlot.CHEST);
            case 39 -> player.getItemBySlot(EquipmentSlot.HEAD);
            case 40 -> player.getItemBySlot(EquipmentSlot.OFFHAND);
            default -> ItemStack.EMPTY;
        };
    }

    static void setSlotStack(ServerPlayer player, int slot, ItemStack stack) {
        if (slot >= 0 && slot < 36) {
            player.getInventory().setItem(slot, stack);
            return;
        }
        switch (slot) {
            case 36 -> player.setItemSlot(EquipmentSlot.FEET, stack);
            case 37 -> player.setItemSlot(EquipmentSlot.LEGS, stack);
            case 38 -> player.setItemSlot(EquipmentSlot.CHEST, stack);
            case 39 -> player.setItemSlot(EquipmentSlot.HEAD, stack);
            case 40 -> player.setItemSlot(EquipmentSlot.OFFHAND, stack);
            default -> throw new Failure("背包槽位无效");
        }
    }

    static void syncInventory(ServerPlayer player) {
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastChanges();
        if (player.containerMenu != player.inventoryMenu) {
            player.containerMenu.broadcastChanges();
        }
    }

    private static List<EffectRecord> statusEffects(ServerPlayer player) {
        List<EffectRecord> effects = new ArrayList<>();
        Collection<MobEffectInstance> active = player.getActiveEffectsMap().values();
        for (MobEffectInstance effect : active) {
            ResourceLocation id = BuiltInRegistries.MOB_EFFECT.getKey(effect.getEffect().value());
            if (id == null) {
                continue;
            }
            EffectRecord record = new EffectRecord();
            record.id = id.toString();
            record.duration = effect.getDuration();
            record.amplifier = effect.getAmplifier();
            record.ambient = effect.isAmbient();
            record.showParticles = effect.isVisible();
            record.showIcon = effect.showIcon();
            effects.add(record);
        }
        return effects;
    }

    private static String firstRoleTag(ServerPlayer player) {
        for (String tag : ROLE_TAGS) {
            if (player.getTags().contains(tag)) {
                return tag;
            }
        }
        return null;
    }

    private static void applySnapshot(ServerPlayer actor, HotBackpackPackets.Preview preview, UUID targetUuid) {
        request(actor, store -> restore(actor, store, targetUuid, requirePreview(store, preview), false));
    }

    private static UUID undo(ServerPlayer actor, Store store, HotBackpackPackets.UndoApplyC2S packet) {
        UUID target = packet.targetUuid();
        String id = target.toString();
        var slot = store.slotUndo.get(id);
        if (packet.slotUndo() != (slot != null)) {
            throw new Failure("撤回目标的上次操作已变化，请刷新后重新确认");
        }
        if (slot == null) {
            restore(actor, store, target, store.undoFor(id), true);
            return null;
        }

        var server = actor.getServer();
        requireActive(server, actor);
        var ops = actor.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var change = slot.change(ops, target, actor.getUUID(), packet.slotUndoToken(),
                SLOT_CURSORS.get(actor.connection), index -> slotStack(actor, index),
                (index, stack) -> setSlotStack(actor, index, stack));
        store.slotUndo.remove(id);
        save(server, store, List.of(change));
        SLOT_CURSORS.remove(actor.connection);
        syncInventory(actor);
        actor.sendSystemMessage(Component.literal("§a已撤回上次背包槽位操作"));
        syncAll(server, store, actor, id);
        return slot.token();
    }

    private static void restore(ServerPlayer actor, Store store, UUID targetUuid, Snapshot data, boolean undo) {
        var server = actor.getServer();
        var target = server.getPlayerList().getPlayer(targetUuid);
        String id = targetUuid.toString();
        if (target == null) {
            ArchiveRestore.prepare(server, data, undo);
            if (undo) {
                store.pendingApply.remove(id);
                store.pendingUndo.add(id);
            } else {
                store.pendingUndo.remove(id);
                store.pendingApply.put(id, data);
            }
            PlayerRecord record = store.records.computeIfAbsent(id, ignored -> new PlayerRecord());
            record.uuid = id;
            if (record.name == null || record.name.isBlank()) {
                record.name = "离线玩家 " + shortUuid(targetUuid);
            }
            record.online = false;
            save(server, store, List.of());
            actor.sendSystemMessage(Component.literal(undo ? "§e目标离线，已设置下次上线撤回" : "§e目标离线，已设置为下次上线应用"));
            syncAll(server, store, null, null);
            return;
        }
        var changes = plan(server, store, target, data, undo);
        if (changes.isEmpty()) {
            actor.sendSystemMessage(Component.literal("§e目标已与存档一致，未更改撤回记录"));
            return;
        }
        save(server, store, changes);
        actor.sendSystemMessage(Component.literal((undo ? "§a已撤回上次操作：" : "§a已应用玩家存档到 ") + target.getName().getString()));
        syncAll(server, store, actor, id);
    }

    private static void requireActive(MinecraftServer server, ServerPlayer player) {
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !player.isAlive() || player.hasDisconnected()) {
            throw new Failure("目标玩家已离线或正在重生");
        }
    }

    private static List<Change> plan(MinecraftServer server, Store store, ServerPlayer player, Snapshot data, boolean undo) {
        requireActive(server, player);
        var next = ArchiveRestore.prepare(server, data, undo);
        var before = capture(player, UNDOABLE_REASON_PREFIX + "apply-snapshot");
        before.recordAbsentScores(next.scores().values().keySet());
        var original = ArchiveRestore.prepare(server, before, true);
        if (!undo && next.matches(original, player.getMaxHealth())) {
            return List.of();
        }
        String id = player.getUUID().toString();
        if (undo) {
            store.undo.remove(id);
        } else {
            store.undo.put(id, before);
            addSnapshot(store, player, before);
        }
        store.slotUndo.remove(id);
        store.pendingApply.remove(id);
        store.pendingUndo.remove(id);
        return next.changes(player, original);
    }

    private static void editSnapshotSlot(Store store, ServerPlayer actor, HotBackpackPackets.EditSlotC2S packet) {
        int slot = packet.slot();
        var data = requirePreview(store, packet.preview());
        if (data.items == null || data.items.size() != INVENTORY_SLOT_COUNT || slot < 0 || slot >= INVENTORY_SLOT_COUNT) {
            throw new Failure("没有找到可编辑的存档槽位");
        }
        var ops = actor.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        if (!data.editSlot(ops, slot, packet.expected(), packet.replacement())) {
            throw new Failure("槽位没有变化");
        }
        save(actor.getServer(), store, List.of());
        SLOT_CURSORS.remove(actor.connection);
        syncAll(actor.getServer(), store, null, null);
    }

    private static UUID editOwnSlot(Store store, ServerPlayer player, HotBackpackPackets.EditSlotC2S packet) {
        int slot = packet.slot();
        if (slot < 0 || slot >= INVENTORY_SLOT_COUNT) {
            throw new Failure("背包槽位无效");
        }
        requireActive(player.getServer(), player);
        var ops = player.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var original = slotStack(player, slot);
        requireUnchanged(ops, original, packet.expected());
        var next = ArchiveRestore.item(ops, packet.replacement());
        if (ItemStack.matches(original, next)) {
            throw new Failure("槽位没有变化");
        }
        var before = capture(player, LIVE_SLOT_REASON + slot);
        String id = player.getUUID().toString();
        var undo = new SlotUndo(UUID.randomUUID(), slot, before.items.get(slot), packet.replacement());
        store.pendingUndo.remove(id);
        store.undo.remove(id);
        store.slotUndo.put(id, undo);
        addSnapshot(store, player, before);
        var change = new Change(() -> setSlotStack(player, slot, next), () -> setSlotStack(player, slot, original));
        save(player.getServer(), store, List.of(change));
        SLOT_CURSORS.put(player.connection, undo.token());
        syncInventory(player);
        syncAll(player.getServer(), store, player, id);
        return undo.token();
    }

    private static void requireUnchanged(DynamicOps<JsonElement> ops, ItemStack original, String expected) {
        if (!ItemStack.matches(original, ArchiveRestore.item(ops, expected))) {
            throw new Failure("槽位已发生变化，请刷新后再编辑");
        }
    }

    static Snapshot findBatchSnapshot(Store store, UUID uuid, long timestamp, String tag) {
        PlayerRecord record = store.records.get(uuid.toString());
        if (record == null) {
            return null;
        }
        String reason = "tag-batch:" + tag;
        for (Snapshot snapshot : record.history) {
            if (snapshot.timestamp == timestamp && reason.equals(snapshot.reason)) {
                return snapshot;
            }
        }
        return null;
    }

    static Snapshot requirePreview(Store store, HotBackpackPackets.Preview preview) {
        var record = store.records.get(preview.sourceUuid().toString());
        if (record != null) {
            for (var snapshot : record.history) {
                if (snapshot.timestamp == preview.timestamp() && preview.archiveId().equals(snapshot.archiveId)
                        && snapshot.revision == preview.revision()) {
                    return snapshot;
                }
            }
        }
        throw new Failure("存档预览已过期，请刷新并重新确认原存档");
    }

    private record View(Map<String, PlayerRecord> records, Set<String> slotUndoTargets, String undoTarget) {}

    private static void syncTo(ServerPlayer player, Store store) {
        markOnlinePlayers(player.getServer(), store);
        ServerPlayNetworking.send(player, new HotBackpackPackets.StateS2C(
                GSON.toJson(new View(store.records, store.slotUndo.keySet(), null))));
    }

    private static void syncAll(MinecraftServer server, Store store, ServerPlayer actor, String undoTarget) {
        markOnlinePlayers(server, store);
        HotBackpackPackets.StateS2C shared = null;
        for (var player : server.getPlayerList().getPlayers()) {
            if (player == actor) {
                ServerPlayNetworking.send(player, new HotBackpackPackets.StateS2C(
                        GSON.toJson(new View(store.records, store.slotUndo.keySet(), undoTarget))));
            } else {
                if (shared == null) {
                    shared = new HotBackpackPackets.StateS2C(
                            GSON.toJson(new View(store.records, store.slotUndo.keySet(), null)));
                }
                ServerPlayNetworking.send(player, shared);
            }
        }
    }

    private static void markOnlinePlayers(MinecraftServer server, Store store) {
        for (PlayerRecord record : store.records.values()) {
            record.online = false;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerRecord record = store.records.computeIfAbsent(player.getUUID().toString(), ignored -> new PlayerRecord());
            record.uuid = player.getUUID().toString();
            record.name = player.getName().getString();
            record.online = true;
            record.roleTag = firstRoleTag(player);
        }
    }

    static Store read(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            Store loaded = GSON.fromJson(reader, Store.class);
            if (loaded == null || loaded.records == null || loaded.records.containsValue(null)) {
                throw new Failure("存档文件不完整，禁止覆盖");
            }
            return loaded.sanitized();
        } catch (NoSuchFileException absent) {
            return new Store();
        }
    }

    private static void save(MinecraftServer server, Store store, List<Change> changes) {
        try {
            write(path(server), store, changes);
        } catch (Failure e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new Failure("无法完成写入，请检查服务端日志", e);
        }
    }

    static void write(Path file, Store store, List<Change> changes) throws IOException {
        Files.createDirectories(file.getParent());
        Path staged = Files.createTempFile(file.getParent(), "player-archive-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(staged)) {
                GSON.toJson(store, writer);
            }
            ArchiveRestore.publish(staged, file, changes);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("monvhua_hot_backpack_save.json");
    }

    private static String shortUuid(UUID uuid) {
        String raw = uuid.toString();
        return raw.substring(0, Math.min(8, raw.length()));
    }

    record SlotUndo(UUID token, int slot, String before, String after) {
        Change change(DynamicOps<JsonElement> ops, UUID target, UUID actor, UUID requestedToken, UUID sessionToken,
                IntFunction<ItemStack> readSlot, BiConsumer<Integer, ItemStack> writeSlot) {
            if (!target.equals(actor)) {
                throw new Failure("只能撤回自己的背包槽位操作");
            }
            if (token == null || !token.equals(requestedToken) || !token.equals(sessionToken)) {
                throw new Failure("背包槽位撤回需要操作时的手上物品，重连或更改手上物品后不能撤回");
            }
            if (slot < 0 || slot >= INVENTORY_SLOT_COUNT) {
                throw new Failure("撤回槽位无效");
            }
            var current = readSlot.apply(slot);
            if (!ItemStack.matches(current, ArchiveRestore.item(ops, after))) {
                throw new Failure("撤回槽位已发生变化，未撤回");
            }
            var previous = ArchiveRestore.item(ops, before);
            return new Change(() -> writeSlot.accept(slot, previous), () -> writeSlot.accept(slot, current));
        }
    }

    public static final class Store {
        public Map<String, PlayerRecord> records = new LinkedHashMap<>();
        public Map<String, Snapshot> pendingApply = new LinkedHashMap<>();
        public Map<String, Snapshot> undo = new LinkedHashMap<>();
        Map<String, SlotUndo> slotUndo = new LinkedHashMap<>();
        public Map<String, Boolean> guardedApply = new LinkedHashMap<>();
        public Set<String> pendingUndo = new LinkedHashSet<>();

        Snapshot undoFor(String id) {
            Snapshot prior = undo.get(id);
            // Legacy slot edits have no verified slot post-image or associated cursor.
            if (prior == null || prior.resetScores == null || !id.equals(prior.uuid)
                    || (prior.reason != null && prior.reason.startsWith(UNDOABLE_REASON_PREFIX + LIVE_SLOT_REASON))) {
                throw new Failure("没有可撤回的已成功操作");
            }
            return prior;
        }

        Store sanitized() {
            if (pendingApply == null) {
                pendingApply = new LinkedHashMap<>();
            }
            if (pendingUndo == null) {
                pendingUndo = new LinkedHashSet<>();
            }
            if (undo == null) {
                undo = new LinkedHashMap<>();
            }
            if (slotUndo == null) {
                slotUndo = new LinkedHashMap<>();
            }
            if (guardedApply == null) {
                guardedApply = new LinkedHashMap<>();
            }
            for (PlayerRecord record : records.values()) {
                record.sanitized();
            }
            return this;
        }
    }

    public static final class PlayerRecord {
        public String uuid = "";
        public String name = "";
        public String roleTag = "";
        public boolean online;
        public List<Snapshot> history = new ArrayList<>();

        PlayerRecord sanitized() {
            if (history == null) {
                history = new ArrayList<>();
            }
            history.removeIf(snapshot -> snapshot == null);
            for (int index = 0; index < history.size(); index++) {
                var snapshot = history.get(index);
                if (snapshot.archiveId == null) {
                    // Even identical legacy rows need distinct, repeatable IDs until the first write persists them.
                    var identity = new StringBuilder().append(index).append(':');
                    GSON.toJson(snapshot, identity);
                    snapshot.archiveId = UUID.nameUUIDFromBytes(identity.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            return this;
        }
    }

    public static final class Snapshot {
        public String uuid = "";
        public String name = "";
        public String roleTag = "";
        public long timestamp;
        public UUID archiveId;
        public long revision;
        public String reason = "";
        public List<String> items = new ArrayList<>(INVENTORY_SLOT_COUNT);
        // Missing JSON fields must remain distinguishable from valid zero values and an empty inventory.
        public List<String> tags;
        public Map<String, Integer> scoreboard;
        public List<EffectRecord> effects;
        public Float health;
        public Float absorption;
        public Integer food;
        public Float saturation;
        public Integer experienceLevel;
        public Float experienceProgress;
        public Integer totalExperience;
        public Integer selectedSlot;
        public String gameMode;
        public String dimension;
        public Double x;
        public Double y;
        public Double z;
        public Float yaw;
        public Float pitch;

        // Only committed pre-images have this field. Undo must remove a new score, not set it to zero.
        public List<String> resetScores;

        void recordAbsentScores(Set<Objective> incoming) {
            resetScores = new ArrayList<>();
            for (var objective : incoming) {
                if (!scoreboard.containsKey(objective.getName())) {
                    resetScores.add(objective.getName());
                }
            }
        }

        boolean editSlot(DynamicOps<JsonElement> ops, int slot, String expected, String json) {
            var original = ArchiveRestore.item(ops, items.get(slot));
            requireUnchanged(ops, original, expected);
            if (ItemStack.matches(original, ArchiveRestore.item(ops, json))) {
                return false;
            }
            if (reason == null || !reason.startsWith("tag-batch:")) {
                reason = "edit-archive-slot:" + slot;
            }
            items.set(slot, json);
            revision++;
            return true;
        }

        public String displayTime() {
            return TIME_FORMAT.format(Instant.ofEpochMilli(timestamp));
        }
    }

    public static final class EffectRecord {
        public String id = "";
        public Integer duration;
        public Integer amplifier;
        public boolean ambient;
        public boolean showParticles = true;
        public boolean showIcon = true;
    }
}
