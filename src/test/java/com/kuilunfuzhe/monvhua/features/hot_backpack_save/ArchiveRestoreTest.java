package com.kuilunfuzhe.monvhua.features.hot_backpack_save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.numbers.BlankFormat;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

import com.kuilunfuzhe.monvhua.features.hot_backpack_save.ArchiveRestore.Change;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.ArchiveRestore.Failure;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.HotBackpackSaveFeature.PlayerRecord;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.HotBackpackSaveFeature.SlotUndo;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.HotBackpackSaveFeature.Snapshot;
import com.kuilunfuzhe.monvhua.features.hot_backpack_save.HotBackpackSaveFeature.Store;
import com.kuilunfuzhe.monvhua.network.hot_backpack_save.HotBackpackPackets.Preview;

class ArchiveRestoreTest {
    private static final String ID = "00000000-0000-0000-0000-000000000001";
    private final ScoreHolder player = ScoreHolder.forNameOnly("Archivist");
    private final Scoreboard board = new Scoreboard();
    private Objective points;
    private Objective extra;

    @TempDir
    Path directory;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void scores() {
        points = objective("points", ObjectiveCriteria.DUMMY);
        extra = objective("extra", ObjectiveCriteria.DUMMY);
        board.getOrCreatePlayerScore(player, points).set(7);
    }

    @Test
    void legacyHealthIsDerivedWithoutTryingToWriteOrUndoIt() {
        var health = objective("xl", ObjectiveCriteria.HEALTH);
        var incoming = new Snapshot();
        incoming.health = 12.0F;
        incoming.scoreboard = Map.of("points", 5, "xl", 8);
        var saved = before(incoming);
        var change = change(incoming, saved);
        change.apply().run();
        assertNull(board.getPlayerScoreInfo(player, health));
        assertEquals(5, board.getPlayerScoreInfo(player, points).value());
        change.rollback().run();
        assertEquals(7, board.getPlayerScoreInfo(player, points).value());
        assertTrue(saved.resetScores.isEmpty());
    }

    @Test
    void unsupportedReadOnlyOrRemovedObjectiveRejectsBeforeAnyScoreChanges() {
        var derived = objective("derived", ObjectiveCriteria.AIR);
        board.getOrCreatePlayerScore(player, derived);
        assertEquals(Map.of("points", 7), ArchiveRestore.captureScores(board, player));
        for (String name : List.of("derived", "removed")) {
            var incoming = new Snapshot();
            incoming.health = 20.0F;
            incoming.scoreboard = Map.of("points", 5, name, 8);
            Failure failure = assertThrows(Failure.class, () -> ArchiveRestore.scores(board, incoming, false).apply(board, player));
            assertTrue(failure.getMessage().contains(name));
            assertEquals(7, board.getPlayerScoreInfo(player, points).value());
        }
    }

    @Test
    void undoRestoresZeroAndAbsenceAsDistinctStatesAfterReload() throws IOException {
        board.getOrCreatePlayerScore(player, points).set(0);
        var incoming = new Snapshot();
        incoming.scoreboard = Map.of("extra", 11, "points", 13);
        var saved = before(incoming);
        var file = directory.resolve("archive.json");
        var store = new Store();
        store.undo.put(ID, saved);
        var record = new PlayerRecord();
        record.history.add(saved);
        store.records.put(ID, record);
        HotBackpackSaveFeature.write(file, store, List.of(change(incoming, saved)));
        assertEquals(11, board.getPlayerScoreInfo(player, extra).value());
        assertEquals(13, board.getPlayerScoreInfo(player, points).value());

        var reloaded = HotBackpackSaveFeature.read(file);
        var history = reloaded.records.get(ID).history.getFirst();
        history.scoreboard.put("points", 90);
        var other = ScoreHolder.forNameOnly("Other");
        board.getOrCreatePlayerScore(other, extra).set(37);
        ArchiveRestore.scores(board, history, false).apply(board, other);
        assertEquals(37, board.getPlayerScoreInfo(other, extra).value());
        assertEquals(90, board.getPlayerScoreInfo(other, points).value());

        var undo = reloaded.undoFor(ID);
        ArchiveRestore.scores(board, undo, true).apply(board, player);
        assertEquals(0, board.getPlayerScoreInfo(player, points).value());
        assertNull(board.getPlayerScoreInfo(player, extra));
        reloaded.undo.remove(ID);
        HotBackpackSaveFeature.write(file, reloaded, List.of());
        assertThrows(Failure.class, () -> HotBackpackSaveFeature.read(file).undoFor(ID));
    }

    @Test
    void lateFailureRevertsEveryAttemptedRecipientAndPreservesCommittedUndoAndPendingRequest() throws IOException {
        var file = directory.resolve("archive.json");
        var committed = new Store();
        var incoming = new Snapshot();
        incoming.scoreboard = Map.of("points", 21, "extra", 4);
        Snapshot saved = before(incoming);
        committed.undo.put(ID, saved);
        committed.pendingUndo.add(ID);
        HotBackpackSaveFeature.write(file, committed, List.of());
        var next = HotBackpackSaveFeature.read(file);
        next.undo.clear();
        next.pendingUndo.clear();
        var second = ScoreHolder.forNameOnly("Second");
        var readOnly = objective("health", ObjectiveCriteria.HEALTH);
        var interrupted = new Change(() -> {
            board.getOrCreatePlayerScore(second, points).set(5);
            board.getOrCreatePlayerScore(second, readOnly).set(12);
        }, () -> board.resetSinglePlayerScore(second, points));
        var changes = List.of(change(incoming, saved), interrupted);
        assertThrows(IllegalStateException.class, () -> HotBackpackSaveFeature.write(file, next, changes));
        assertNull(board.getPlayerScoreInfo(second, points));
        assertEquals(7, board.getPlayerScoreInfo(player, points).value());
        assertNull(board.getPlayerScoreInfo(player, extra));
        var previous = HotBackpackSaveFeature.read(file);
        assertEquals(7, previous.undoFor(ID).scoreboard.get("points"));
        assertTrue(previous.pendingUndo.contains(ID));
    }

    @Test
    void finalRenameFailureRestoresTheLiveScoreAndKeepsTheDestination() throws IOException {
        Path target = Files.createDirectory(directory.resolve("blocked"));
        Path keep = Files.writeString(target.resolve("keep"), "old");
        var incoming = new Snapshot();
        incoming.scoreboard = Map.of("points", 27);
        var operation = change(incoming, before(incoming));
        assertThrows(IOException.class, () -> HotBackpackSaveFeature.write(target, new Store(), List.of(operation)));
        assertEquals(7, board.getPlayerScoreInfo(player, points).value());
        assertEquals("old", Files.readString(keep));
    }

    @Test
    void failedUndoRestoresTheUnlockedTriggerWithItsOriginalFormatting() throws IOException {
        var trigger = objective("enter_dream", ObjectiveCriteria.TRIGGER);
        var access = board.getOrCreatePlayerScore(player, trigger);
        var display = Component.literal("Dream");
        access.set(2);
        access.unlock();
        access.display(display);
        access.numberFormatOverride(BlankFormat.INSTANCE);

        var undo = new Snapshot();
        undo.scoreboard = Map.of("points", 0);
        undo.resetScores = List.of(trigger.getName());
        var target = ArchiveRestore.scores(board, undo, true);
        var prior = ArchiveRestore.scores(board, before(undo), true);
        var operation = target.change(board, player, prior);
        Path blocked = Files.createDirectory(directory.resolve("blocked"));
        Files.writeString(blocked.resolve("keep"), "old");
        assertThrows(IOException.class, () -> HotBackpackSaveFeature.write(blocked, new Store(), List.of(operation)));

        var restored = board.getPlayerScoreInfo(player, trigger);
        assertEquals(2, restored.value());
        assertFalse(restored.isLocked());
        assertEquals(display, board.getOrCreatePlayerScore(player, trigger).display());
        assertEquals(BlankFormat.INSTANCE, restored.numberFormat());
    }

    private static final String PLAYER = """
            {
              "dimension":"minecraft:overworld", "x":0, "y":0, "z":0, "yaw":0, "pitch":0,
              "gameMode":"SURVIVAL", "selectedSlot":0, "tags":[], "effects":[], "health":20,
              "food":20, "saturation":5, "absorption":0, "totalExperience":0,
              "experienceLevel":0, "experienceProgress":0
            }
            """;

    @Test
    void validZeroValuesCannotStandInForMissingPlayerData() {
        var json = JsonParser.parseString(PLAYER).getAsJsonObject();
        var gson = new Gson();
        assertEquals(GameType.SURVIVAL, ArchiveRestore.validatePlayer(gson.fromJson(json, Snapshot.class)));
        for (String key : json.keySet()) {
            var partial = json.deepCopy();
            partial.remove(key);
            var snapshot = gson.fromJson(partial, Snapshot.class);
            assertThrows(Failure.class, () -> ArchiveRestore.validatePlayer(snapshot), key);
        }
    }

    @Test
    void missingEffectFieldsAreNotExpiredOrLevelZeroEffects() {
        var gson = new Gson();
        var effect = JsonParser.parseString("""
                {"id":"minecraft:speed","duration":-1,"amplifier":0}
                """).getAsJsonObject();
        var valid = new Snapshot();
        valid.effects = List.of(gson.fromJson(effect, HotBackpackSaveFeature.EffectRecord.class));
        assertEquals(-1, ArchiveRestore.effects(valid).values().iterator().next().getDuration());
        for (String key : List.of("duration", "amplifier")) {
            var partial = effect.deepCopy();
            partial.remove(key);
            var data = new Snapshot();
            data.effects = List.of(gson.fromJson(partial, HotBackpackSaveFeature.EffectRecord.class));
            assertThrows(Failure.class, () -> ArchiveRestore.effects(data), key);
        }
    }

    @Test
    void reapplyingTheSameContentsDoesNotNeedAnotherUndoPoint() {
        var gson = new Gson();
        var saved = gson.fromJson(PLAYER, Snapshot.class);
        var live = gson.fromJson(PLAYER, Snapshot.class);
        saved.tags = List.of("team", "guest");
        live.tags = List.of("guest", "team");
        saved.scoreboard = Map.of("points", 1);
        live.scoreboard = Map.of("points", 1, "extra", 2);
        saved.items = new ArrayList<>(Collections.nCopies(41, ""));
        live.items = new ArrayList<>(saved.items);
        saved.items.set(1, "{\"id\":\"minecraft:paper\",\"count\":1}");
        live.items.set(1, "{\"count\":1,\"id\":\"minecraft:paper\"}");
        saved.health = 24F;
        var next = state(saved);
        assertTrue(next.matches(state(live), 20F));
        assertFalse(next.matches(state(live), 24F));
        live.scoreboard = Map.of("extra", 2);
        assertFalse(next.matches(state(live), 20F));
        live.scoreboard = saved.scoreboard;
        live.items.set(1, "");
        assertFalse(next.matches(state(live), 20F));
        live.items.set(1, saved.items.get(1));
        live.yaw = 10F;
        assertFalse(next.matches(state(live), 20F));
    }

    private ArchiveRestore.State state(Snapshot data) {
        return new ArchiveRestore.State(data, null, ArchiveRestore.validatePlayer(data),
                ArchiveRestore.inventory(JsonOps.INSTANCE, data.items), ArchiveRestore.effects(data),
                ArchiveRestore.scores(board, data, false));
    }

    @Test
    void delayedAndRejectedEditsCannotDuplicateOrLoseTheCursorStack() {
        var cursor = new SlotCursor();
        var paper = new ItemStack(Items.PAPER);
        var take = cursor.begin(paper, false);
        assertTrue(take.slot().isEmpty());
        assertNull(cursor.begin(paper, false));
        assertTrue(cursor.held().isEmpty());
        assertTrue(cursor.finish(take.id(), true, null));
        assertEquals(1, cursor.held().getCount());
        var place = cursor.begin(ItemStack.EMPTY, false);
        assertEquals(1, place.slot().getCount());
        assertFalse(cursor.finish(take.id(), true, null));
        assertNull(cursor.begin(ItemStack.EMPTY, false));
        assertTrue(cursor.finish(place.id(), false, null));
        assertEquals(1, cursor.held().getCount());
        var retry = cursor.begin(ItemStack.EMPTY, false);
        assertTrue(cursor.finish(retry.id(), true, null));
        assertTrue(cursor.held().isEmpty());
        assertNull(cursor.begin(ItemStack.EMPTY, false));
    }

    @Test
    void rightClickSplitsThenPlacesOneOnlyAfterAcknowledgment() {
        var cursor = new SlotCursor();
        var paper = new ItemStack(Items.PAPER, 5);
        var take = cursor.begin(paper, true);
        assertEquals(2, take.slot().getCount());
        assertEquals(5, paper.getCount());
        cursor.finish(take.id(), true, null);
        assertEquals(3, cursor.held().getCount());
        var place = cursor.begin(take.slot(), true);
        assertEquals(3, place.slot().getCount());
        assertEquals(3, cursor.held().getCount());
        cursor.finish(place.id(), true, null);
        assertEquals(2, cursor.held().getCount());
    }

    @Test
    void onlyTheMatchingLiveUndoAcknowledgmentRestoresTheCursor() {
        var token = new UUID(0, 10);
        var cursor = new SlotCursor();
        cursor.pick(new ItemStack(Items.PAPER, 4));
        var swap = cursor.begin(new ItemStack(Items.DIAMOND, 2), false);
        cursor.finish(swap.id(), true, token);

        var wholeUndo = cursor.beginUndo(false);
        assertNull(wholeUndo.token());
        cursor.finish(wholeUndo.id(), true, null);
        assertTrue(cursor.held().is(Items.DIAMOND));

        var rejected = cursor.beginUndo(true);
        assertEquals(token, rejected.token());
        assertNull(cursor.begin(ItemStack.EMPTY, false));
        assertTrue(cursor.finish(rejected.id(), false, null));
        assertTrue(cursor.held().is(Items.DIAMOND));

        var retry = cursor.beginUndo(true);
        assertFalse(cursor.finish(rejected.id(), true, token));
        assertTrue(cursor.held().is(Items.DIAMOND));
        assertTrue(cursor.finish(retry.id(), true, token));
        assertTrue(cursor.held().is(Items.PAPER));
        assertEquals(4, cursor.held().getCount());
        assertNull(cursor.beginUndo(true).token());
    }

    @Test
    void laterCursorChangesAndAReplacementConnectionDoNotReuseAnOldUndo() {
        var token = new UUID(0, 11);
        var paper = new ItemStack(Items.PAPER, 2);
        var cursor = new SlotCursor();
        var take = cursor.begin(paper, false);
        cursor.finish(take.id(), true, token);

        var reconnect = new SlotCursor();
        var disconnectedUndo = reconnect.beginUndo(true);
        assertNull(disconnectedUndo.token());
        assertFalse(reconnect.finish(take.id(), true, token));
        assertTrue(reconnect.held().isEmpty());

        var attemptedEdit = cursor.begin(ItemStack.EMPTY, false);
        cursor.finish(attemptedEdit.id(), false, null);
        var undo = cursor.beginUndo(true);
        assertEquals(token, undo.token());
        cursor.finish(undo.id(), false, null);

        cursor.pick(paper.copy());
        var discardedUndo = cursor.beginUndo(true);
        assertNull(discardedUndo.token());
        cursor.finish(discardedUndo.id(), false, null);
        var liveEdit = cursor.begin(ItemStack.EMPTY, true);
        cursor.finish(liveEdit.id(), true, new UUID(0, 12));
        var archiveEdit = cursor.begin(ItemStack.EMPTY, false);
        cursor.finish(archiveEdit.id(), true, null);
        assertNull(cursor.beginUndo(true).token());
    }

    @Test
    void slotUndoOnlyChangesItsOriginalSlotAndRequiresTheOriginalTargetAndCursor() throws IOException {
        var target = UUID.fromString(ID);
        var other = new UUID(0, 2);
        var token = new UUID(0, 13);
        var undo = new SlotUndo(token, 0, "{\"id\":\"minecraft:paper\",\"count\":4}", "");
        var unrelated = new ItemStack(Items.DIAMOND);
        var slots = new ItemStack[] { ItemStack.EMPTY, unrelated };
        var file = directory.resolve("archive.json");
        var committed = new Store();
        committed.slotUndo.put(ID, undo);
        HotBackpackSaveFeature.write(file, committed, List.of());
        var loaded = HotBackpackSaveFeature.read(file);
        var persisted = loaded.slotUndo.get(ID);
        assertThrows(Failure.class, () -> persisted.change(JsonOps.INSTANCE, target, other, token, token,
                slot -> slots[slot], (slot, stack) -> slots[slot] = stack));
        assertThrows(Failure.class, () -> persisted.change(JsonOps.INSTANCE, target, target, token, null,
                slot -> slots[slot], (slot, stack) -> slots[slot] = stack));
        assertThrows(Failure.class, () -> persisted.change(JsonOps.INSTANCE, target, target, other, token,
                slot -> slots[slot], (slot, stack) -> slots[slot] = stack));
        slots[0] = new ItemStack(Items.PAPER, 3);
        assertThrows(Failure.class, () -> persisted.change(JsonOps.INSTANCE, target, target, token, token,
                slot -> slots[slot], (slot, stack) -> slots[slot] = stack));
        assertEquals(3, slots[0].getCount());

        slots[0] = ItemStack.EMPTY;
        var change = persisted.change(JsonOps.INSTANCE, target, target, token, token,
                slot -> slots[slot], (slot, stack) -> slots[slot] = stack);
        loaded.slotUndo.remove(ID);
        var interrupted = new Change(() -> {
            throw new IllegalStateException("late failure");
        }, () -> {});
        assertThrows(IllegalStateException.class, () -> HotBackpackSaveFeature.write(file, loaded, List.of(change, interrupted)));
        assertTrue(slots[0].isEmpty());
        assertTrue(ItemStack.matches(unrelated, slots[1]));
        assertEquals(undo, HotBackpackSaveFeature.read(file).slotUndo.get(ID));

        HotBackpackSaveFeature.write(file, loaded, List.of(change));
        assertTrue(slots[0].is(Items.PAPER));
        assertEquals(4, slots[0].getCount());
        assertTrue(ItemStack.matches(unrelated, slots[1]));
        assertNull(HotBackpackSaveFeature.read(file).slotUndo.get(ID));
    }

    @Test
    void equivalentAndSuccessfulSlotEditsKeepTheBatchEligible() {
        var snapshot = new Snapshot();
        snapshot.reason = "tag-batch:demo";
        snapshot.items.add("");
        snapshot.items.add("{\"id\":\"minecraft:diamond\",\"count\":4}");
        var original = snapshot.items.get(1);
        assertFalse(snapshot.editSlot(JsonOps.INSTANCE, 0, "", ""));
        assertFalse(snapshot.editSlot(JsonOps.INSTANCE, 1, original, "{ \"count\":4, \"id\":\"minecraft:diamond\" }"));
        assertEquals("tag-batch:demo", snapshot.reason);
        assertTrue(snapshot.editSlot(JsonOps.INSTANCE, 1, original, "{\"id\":\"minecraft:diamond\",\"count\":3}"));
        assertThrows(Failure.class, () -> snapshot.editSlot(JsonOps.INSTANCE, 1, original, ""));
        assertEquals("tag-batch:demo", snapshot.reason);
        assertEquals(3, ArchiveRestore.item(JsonOps.INSTANCE, snapshot.items.get(1)).getCount());
    }

    @Test
    void batchLookupStillUsesTheLatestSinglePlayerBatchAfterAnEdit() throws IOException {
        var older = new Snapshot();
        older.reason = "tag-batch:demo";
        older.timestamp = 10;
        older.items.add("");
        var latest = new Snapshot();
        latest.reason = older.reason;
        latest.timestamp = 20;
        latest.items.add("");
        var sameTime = new Snapshot();
        sameTime.reason = "all-player-save";
        sameTime.timestamp = latest.timestamp;
        var record = new PlayerRecord();
        record.history.addAll(List.of(sameTime, latest, older));
        var store = new Store();
        store.records.put(ID, record);
        assertTrue(latest.editSlot(JsonOps.INSTANCE, 0, "", "{\"id\":\"minecraft:paper\",\"count\":3}"));

        var file = directory.resolve("archive.json");
        HotBackpackSaveFeature.write(file, store, List.of());
        var reloaded = HotBackpackSaveFeature.read(file);
        long timestamp = HotBackpackSaveFeature.latestBatchTimestamp(reloaded, "demo");
        var batch = HotBackpackSaveFeature.findBatchSnapshot(reloaded, UUID.fromString(ID), timestamp, "demo");
        assertEquals(20L, timestamp);
        assertEquals(3, ArchiveRestore.item(JsonOps.INSTANCE, batch.items.getFirst()).getCount());
    }

    @Test
    void anEditedPreviewCannotBeAppliedUsingAnOldVersionOrAnotherSource() throws IOException {
        var uuid = UUID.fromString(ID);
        var original = new Snapshot();
        original.timestamp = 20;
        original.items.add("");
        var sameTime = new Snapshot();
        sameTime.timestamp = original.timestamp;
        sameTime.items.add("{\"id\":\"minecraft:diamond\"}");
        var identical = new Snapshot();
        identical.timestamp = original.timestamp;
        identical.items.add("");
        var record = new PlayerRecord();
        record.history.addAll(List.of(sameTime, identical, original));
        var store = new Store();
        store.records.put(ID, record);
        var file = directory.resolve("archive.json");
        HotBackpackSaveFeature.write(file, store, List.of());

        var first = HotBackpackSaveFeature.read(file);
        var seen = first.records.get(ID).history.getLast();
        var twin = first.records.get(ID).history.get(1);
        var twinPreview = new Preview(uuid, twin.timestamp, twin.archiveId, twin.revision);
        var oldPreview = new Preview(uuid, seen.timestamp, seen.archiveId, seen.revision);
        var second = HotBackpackSaveFeature.read(file);
        var edit = HotBackpackSaveFeature.requirePreview(second, oldPreview);
        assertEquals("", edit.items.getFirst());
        assertFalse(edit.editSlot(JsonOps.INSTANCE, 0, "", ""));
        assertEquals("", HotBackpackSaveFeature.requirePreview(second, oldPreview).items.getFirst());
        assertTrue(edit.editSlot(JsonOps.INSTANCE, 0, "", "{\"id\":\"minecraft:paper\",\"count\":3}"));
        HotBackpackSaveFeature.write(file, second, List.of());

        var current = HotBackpackSaveFeature.read(file);
        assertThrows(Failure.class, () -> HotBackpackSaveFeature.requirePreview(current, oldPreview));
        assertEquals("", HotBackpackSaveFeature.requirePreview(current, twinPreview).items.getFirst());
        var fresh = new Preview(uuid, edit.timestamp, edit.archiveId, edit.revision);
        var selected = HotBackpackSaveFeature.requirePreview(current, fresh);
        assertEquals(3, ArchiveRestore.item(JsonOps.INSTANCE, selected.items.getFirst()).getCount());
        var wrongSource = new Preview(new UUID(0, 2), edit.timestamp, edit.archiveId, edit.revision);
        assertThrows(Failure.class, () -> HotBackpackSaveFeature.requirePreview(current, wrongSource));
    }

    @Test
    void failedPublicationCanRestoreAllLayersOfAnExistingEffect() throws IOException {
        var speed = MobEffects.SPEED;
        var weak = new MobEffectInstance(speed, 200, 0, true, false, false);
        var middle = new MobEffectInstance(speed, 80, 1, false, false, true, weak);
        var strong = new MobEffectInstance(speed, 20, 2, false, true, true, middle);
        var copy = ArchiveRestore.copyLiveEffect(JsonOps.INSTANCE, strong);
        var live = new AtomicReference<>(strong);
        var operation = new Change(() -> live.set(new MobEffectInstance(speed, 5)), () -> live.set(copy));
        Path blocked = Files.createDirectory(directory.resolve("blocked"));
        Files.writeString(blocked.resolve("keep"), "old");
        assertThrows(IOException.class, () -> HotBackpackSaveFeature.write(blocked, new Store(), List.of(operation)));

        var restored = live.get();
        assertNotSame(strong, restored);
        var expected = MobEffectInstance.CODEC.encodeStart(JsonOps.INSTANCE, strong).getOrThrow();
        var actual = MobEffectInstance.CODEC.encodeStart(JsonOps.INSTANCE, restored).getOrThrow();
        assertEquals(expected, actual);
    }

    @Test
    void malformedOrTruncatedInventoryCannotBecomeEmptySlots() {
        var items = new ArrayList<>(Collections.nCopies(40, ""));
        assertThrows(Failure.class, () -> ArchiveRestore.inventory(JsonOps.INSTANCE, items));
        items.add("{\"id\":\"minecraft:diamond\",\"count\":4}");
        var hand = ArchiveRestore.inventory(JsonOps.INSTANCE, items)[40];
        assertTrue(hand.is(Items.DIAMOND));
        assertEquals(4, hand.getCount());
        for (String invalid : List.of("{", "null", " ", "{\"id\":\"missing:removed\"}")) {
            items.set(40, invalid);
            assertThrows(Failure.class, () -> ArchiveRestore.inventory(JsonOps.INSTANCE, items));
        }
    }

    @Test
    void legacyPreWriteAndBeforeUndoRecordsCannotMasqueradeAsCommits() throws IOException {
        var file = directory.resolve("legacy.json");
        for (var reason : List.of("undoable:before-undo", "undoable:apply-snapshot")) {
            Files.writeString(file, "{\"undo\":{\"" + ID + "\":{\"uuid\":\"" + ID + "\",\"reason\":\"" + reason + "\"}}}");
            assertThrows(Failure.class, () -> HotBackpackSaveFeature.read(file).undoFor(ID));
        }
    }

    @Test
    void anOldSlotPreImageIsNotAcceptedAsAWholePlayerUndo() throws IOException {
        var store = new Store();
        var prior = new Snapshot();
        prior.uuid = ID;
        prior.reason = "undoable:edit-own-slot:0";
        prior.resetScores = List.of();
        store.undo.put(ID, prior);
        var file = directory.resolve("archive.json");
        HotBackpackSaveFeature.write(file, store, List.of());
        assertThrows(Failure.class, () -> HotBackpackSaveFeature.read(file).undoFor(ID));
    }

    private Objective objective(String name, ObjectiveCriteria criterion) {
        return board.addObjective(name, criterion, Component.literal(name), criterion.getDefaultRenderType(), false, null);
    }

    private Snapshot before(Snapshot incoming) {
        var saved = new Snapshot();
        saved.uuid = ID;
        saved.scoreboard = ArchiveRestore.captureScores(board, player);
        saved.recordAbsentScores(ArchiveRestore.scores(board, incoming, false).values().keySet());
        return saved;
    }

    private Change change(Snapshot incoming, Snapshot saved) {
        var next = ArchiveRestore.scores(board, incoming, false);
        var prior = ArchiveRestore.scores(board, saved, true);
        return next.change(board, player, prior);
    }
}
