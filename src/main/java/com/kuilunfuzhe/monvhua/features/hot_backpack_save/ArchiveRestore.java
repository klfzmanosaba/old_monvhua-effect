package com.kuilunfuzhe.monvhua.features.hot_backpack_save;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

import com.kuilunfuzhe.monvhua.features.dissolve.server.DissolveServerController;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.HotBackpackSaveFeature.Snapshot;
import com.kuilunfuzhe.monvhua.features.sidehotbar.SideHotbar;
import com.kuilunfuzhe.monvhua.features.sidehotbar.SideHotbarSelection;

/** Prepared on the server thread. No player state changes until every recipient and the new file are ready. */
final class ArchiveRestore {
    private ArchiveRestore() {
    }

    static final class Failure extends RuntimeException {
        Failure(String message) {
            super(message);
        }

        Failure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    record Change(Runnable apply, Runnable rollback) {}

    static void publish(Path staged, Path file, List<Change> changes) throws IOException {
        int attempted = 0;
        try {
            while (attempted < changes.size()) {
                // Include the current recipient even when one of its setters throws halfway through.
                Change change = changes.get(attempted++);
                change.apply.run();
            }
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            boolean restored = true;
            while (attempted > 0) {
                try {
                    changes.get(--attempted).rollback.run();
                } catch (RuntimeException rollbackFailure) {
                    restored = false;
                    failure.addSuppressed(rollbackFailure);
                }
            }
            if (!restored) {
                throw new Failure("回退玩家状态时发生错误，请立即检查服务端日志", failure);
            }
            throw failure;
        }
    }

    static ItemStack item(DynamicOps<JsonElement> ops, String json) {
        if (json == null) {
            throw new Failure("存档物品数据缺失");
        }
        if (json.isEmpty()) {
            return ItemStack.EMPTY;
        }
        try {
            ItemStack stack = ItemStack.CODEC.parse(ops, JsonParser.parseString(json))
                    .getOrThrow(error -> new Failure("存档物品无法解析"));
            if (stack.isEmpty()) {
                throw new Failure("存档物品无效");
            }
            return stack;
        } catch (JsonParseException e) {
            throw new Failure("存档物品格式错误", e);
        }
    }

    static ItemStack[] inventory(DynamicOps<JsonElement> ops, List<String> items) {
        if (items == null || items.size() != HotBackpackSaveFeature.INVENTORY_SLOT_COUNT) {
            throw new Failure("存档背包槽位不完整");
        }
        ItemStack[] stacks = new ItemStack[items.size()];
        for (int slot = 0; slot < stacks.length; slot++) {
            stacks[slot] = item(ops, items.get(slot));
        }
        return stacks;
    }

    static Map<String, Integer> captureScores(Scoreboard board, ScoreHolder player) {
        var scores = new LinkedHashMap<String, Integer>();
        for (Objective objective : board.getObjectives()) {
            // Values such as health are derived by Minecraft, not writable player scores.
            if (!objective.getCriteria().isReadOnly()) {
                var score = board.getPlayerScoreInfo(player, objective);
                if (score != null) {
                    scores.put(objective.getName(), score.value());
                }
            }
        }
        return scores;
    }

    private static Objective objective(Scoreboard board, String name, boolean restoringHealth) {
        Objective objective = board.getObjective(name);
        if (objective == null) {
            throw new Failure("存档中的计分项不存在：" + name);
        }
        // Legacy snapshots include the vanilla health display. The actual health is restored from player data.
        if (restoringHealth && objective.getCriteria() == ObjectiveCriteria.HEALTH) {
            return null;
        }
        if (objective.getCriteria().isReadOnly()) {
            throw new Failure("存档包含只读计分项：" + name + "，请重新存档");
        }
        return objective;
    }

    record Scores(Map<Objective, Integer> values, List<Objective> reset) {
        Change change(Scoreboard board, ScoreHolder player, Scores before) {
            // A reset destroys the trigger lock and formatting. Keep those only for the lifetime of the transaction.
            var details = new ArrayList<Runnable>();
            for (var objective : before.values.keySet()) {
                if (!objective.displayAutoUpdate() && !reset.contains(objective)) {
                    continue;
                }
                var info = board.getPlayerScoreInfo(player, objective);
                var display = board.getOrCreatePlayerScore(player, objective).display();
                var format = info.numberFormat();
                boolean locked = info.isLocked();
                details.add(() -> {
                    var score = board.getOrCreatePlayerScore(player, objective);
                    score.display(display);
                    score.numberFormatOverride(format);
                    if (locked) {
                        score.lock();
                    } else {
                        score.unlock();
                    }
                });
            }
            return new Change(() -> apply(board, player), () -> {
                before.apply(board, player);
                details.forEach(Runnable::run);
            });
        }

        void apply(Scoreboard board, ScoreHolder player) {
            values.forEach((objective, value) -> board.getOrCreatePlayerScore(player, objective).set(value));
            for (var objective : reset) {
                board.resetSinglePlayerScore(player, objective);
            }
        }
    }

    static Scores scores(Scoreboard board, Snapshot data, boolean undo) {
        if (data.scoreboard == null) {
            throw new Failure("存档计分板不完整");
        }
        var values = new LinkedHashMap<Objective, Integer>();
        for (var entry : data.scoreboard.entrySet()) {
            if (entry.getValue() == null) {
                throw new Failure("存档分数缺失：" + entry.getKey());
            }
            var objective = objective(board, entry.getKey(), data.health != null);
            if (objective != null) {
                values.put(objective, entry.getValue());
            }
        }
        var reset = new ArrayList<Objective>();
        // The same pre-image may be selected as ordinary history for a different player.
        if (undo) {
            for (String name : data.resetScores) {
                if (name == null || data.scoreboard.containsKey(name)) {
                    throw new Failure("存档分数的撤销记录无效");
                }
                reset.add(objective(board, name, false));
            }
        }
        return new Scores(values, reset);
    }

    static GameType validatePlayer(Snapshot data) {
        if (data.dimension == null || data.x == null || data.y == null || data.z == null || data.yaw == null || data.pitch == null
                || !Double.isFinite(data.x) || !Double.isFinite(data.y) || !Double.isFinite(data.z)
                || !Float.isFinite(data.yaw) || !Float.isFinite(data.pitch)
                || !Level.isInSpawnableBounds(BlockPos.containing(data.x, data.y, data.z))) {
            throw new Failure("存档位置无效");
        }
        GameType mode = null;
        for (GameType candidate : GameType.values()) {
            if (candidate.name().equalsIgnoreCase(data.gameMode)) {
                mode = candidate;
                break;
            }
        }
        if (mode == null || data.selectedSlot == null || !Inventory.isHotbarSlot(data.selectedSlot)
                || data.tags == null || data.tags.size() > 1024 || data.tags.stream().anyMatch(Objects::isNull)
                || data.effects == null || data.health == null || !Float.isFinite(data.health) || data.health <= 0
                || data.absorption == null || !Float.isFinite(data.absorption) || data.food == null
                || data.saturation == null || !Float.isFinite(data.saturation) || data.experienceLevel == null
                || data.experienceProgress == null || !Float.isFinite(data.experienceProgress) || data.totalExperience == null) {
            throw new Failure("存档中的模式或玩家状态无效");
        }
        return mode;
    }

    static State prepare(MinecraftServer server, Snapshot data, boolean undo) {
        GameType mode = validatePlayer(data);
        ResourceLocation dimension = ResourceLocation.tryParse(data.dimension);
        ServerLevel level = dimension == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (level == null) {
            throw new Failure("存档所在维度不可用");
        }
        var effects = effects(data);
        Scores scores = scores(server.getScoreboard(), data, undo);
        var items = inventory(server.registryAccess().createSerializationContext(JsonOps.INSTANCE), data.items);
        return new State(data, level, mode, items, effects, scores);
    }

    static Map<ResourceLocation, MobEffectInstance> effects(Snapshot data) {
        var effects = new LinkedHashMap<ResourceLocation, MobEffectInstance>();
        for (var effect : data.effects) {
            var id = effect == null || effect.id == null ? null : ResourceLocation.tryParse(effect.id);
            if (id == null || effects.containsKey(id) || effect.duration == null || effect.duration < -1
                    || effect.amplifier == null || effect.amplifier < 0 || effect.amplifier > 255) {
                throw new Failure("存档中的状态效果无效");
            }
            var type = BuiltInRegistries.MOB_EFFECT.get(id).orElseThrow(() -> new Failure("找不到状态效果：" + id));
            effects.put(id, new MobEffectInstance(type, effect.duration, effect.amplifier, effect.ambient,
                    effect.showParticles, effect.showIcon));
        }
        effects.values().removeIf(effect -> effect.getDuration() == 0);
        return effects;
    }

    static <T> MobEffectInstance copyLiveEffect(DynamicOps<T> ops, MobEffectInstance original) {
        // The vanilla persistence codec copies the hidden effect chain; the archive display record does not.
        var encoded = MobEffectInstance.CODEC.encodeStart(ops, original)
                .getOrThrow(error -> new Failure("无法保留目标玩家的当前状态效果"));
        var copy = MobEffectInstance.CODEC.parse(ops, encoded)
                .getOrThrow(error -> new Failure("无法保留目标玩家的当前状态效果"));
        copy.copyBlendState(original);
        return copy;
    }

    record State(Snapshot data, ServerLevel level, GameType mode, ItemStack[] items,
            Map<ResourceLocation, MobEffectInstance> effects, Scores scores) {
        private float health(float maxHealth) {
            return Math.min(data.health, maxHealth);
        }

        // Normal restores write only the listed scores. Unrelated live scores must not create a new undo point.
        boolean matches(State before, float maxHealth) {
            var prior = before.data;
            if (level != before.level || mode != before.mode || !data.x.equals(prior.x) || !data.y.equals(prior.y)
                    || !data.z.equals(prior.z) || !data.yaw.equals(prior.yaw) || !data.pitch.equals(prior.pitch)
                    || health(maxHealth) != prior.health || Math.max(0F, data.absorption) != prior.absorption
                    || Math.clamp(data.food, 0, 20) != prior.food || Math.max(0F, data.saturation) != prior.saturation
                    || Math.max(0, data.totalExperience) != prior.totalExperience || Math.max(0, data.experienceLevel) != prior.experienceLevel
                    || Math.clamp(data.experienceProgress, 0F, 1F) != prior.experienceProgress || !data.selectedSlot.equals(prior.selectedSlot)
                    || effects.size() != before.effects.size() || !before.scores.values.entrySet().containsAll(scores.values.entrySet())
                    || (!data.tags.equals(prior.tags) && !new HashSet<>(data.tags).equals(new HashSet<>(prior.tags)))) {
                return false;
            }
            for (var entry : effects.entrySet()) {
                var next = entry.getValue();
                var old = before.effects.get(entry.getKey());
                if (old == null || next.getDuration() != old.getDuration() || next.getAmplifier() != old.getAmplifier()
                        || next.isAmbient() != old.isAmbient() || next.isVisible() != old.isVisible() || next.showIcon() != old.showIcon()) {
                    return false;
                }
            }
            for (int slot = 0; slot < items.length; slot++) {
                if (!ItemStack.matches(items[slot], before.items[slot])) {
                    return false;
                }
            }
            return true;
        }

        List<Change> changes(ServerPlayer player, State before) {
            var liveEffects = player.getActiveEffectsMap().values();
            var previousEffects = new ArrayList<MobEffectInstance>(liveEffects.size());
            if (!liveEffects.isEmpty()) {
                var ops = player.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                for (var effect : liveEffects) {
                    previousEffects.add(copyLiveEffect(ops, effect));
                }
            }
            int side = SideHotbar.selected(player);
            Optional<Runnable> dissolution = before.level == level
                    ? Optional.empty() : DissolveServerController.captureWorldChange(player);
            // Roll back movement last: changing worlds or game mode can clear the client's active side slot.
            var movement = new Change(() -> move(player), () -> {
                before.move(player);
                dissolution.ifPresent(Runnable::run);
                if (side >= 0) {
                    SideHotbar.select(player, side);
                    if (ServerPlayNetworking.canSend(player, SideHotbarSelection.TYPE)) {
                        ServerPlayNetworking.send(player, new SideHotbarSelection(side));
                    }
                }
            });
            return List.of(movement,
                    new Change(() -> changeMode(player), () -> before.changeMode(player)),
                    new Change(() -> contents(player, effects.values()), () -> before.contents(player, previousEffects)),
                    scores.change(player.getScoreboard(), player, before.scores));
        }

        private void move(ServerPlayer player) {
            if (player.level() == level && player.getX() == data.x && player.getY() == data.y && player.getZ() == data.z
                    && player.getYRot() == data.yaw && player.getXRot() == data.pitch) {
                return;
            }
            if (!player.teleportTo(level, data.x, data.y, data.z, Set.of(), data.yaw, data.pitch, false)) {
                throw new Failure("目标玩家传送失败");
            }
        }

        private void changeMode(ServerPlayer player) {
            if (player.gameMode.getGameModeForPlayer() != mode && !player.setGameMode(mode)) {
                throw new Failure("目标玩家游戏模式切换失败");
            }
        }

        private void contents(ServerPlayer player, Collection<MobEffectInstance> appliedEffects) {
            for (int slot = 0; slot < items.length; slot++) {
                HotBackpackSaveFeature.setSlotStack(player, slot, items[slot]);
            }
            if (player.getInventory().getSelectedSlot() != data.selectedSlot) {
                player.getInventory().setSelectedSlot(data.selectedSlot);
                player.connection.send(new ClientboundSetHeldSlotPacket(data.selectedSlot));
            }
            var tags = new HashSet<>(data.tags);
            for (String old : List.copyOf(player.getTags())) {
                if (!tags.contains(old)) {
                    player.removeTag(old);
                }
            }
            for (String tag : data.tags) {
                if (!player.getTags().contains(tag) && !player.addTag(tag)) {
                    throw new Failure("目标玩家标签写入失败");
                }
            }
            player.removeAllEffects();
            for (var effect : appliedEffects) {
                if (!player.addEffect(effect)) {
                    throw new Failure("目标玩家状态效果写入失败");
                }
            }
            player.setHealth(health(player.getMaxHealth()));
            player.setAbsorptionAmount(Math.max(0.0F, data.absorption));
            player.getFoodData().setFoodLevel(Math.clamp(data.food, 0, 20));
            player.getFoodData().setSaturation(Math.max(0.0F, data.saturation));
            player.setExperienceLevels(Math.max(0, data.experienceLevel));
            player.experienceProgress = Math.clamp(data.experienceProgress, 0.0F, 1.0F);
            player.totalExperience = Math.max(0, data.totalExperience);
            HotBackpackSaveFeature.syncInventory(player);
        }
    }
}
