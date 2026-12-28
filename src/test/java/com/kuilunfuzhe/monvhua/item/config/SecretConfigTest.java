package com.kuilunfuzhe.monvhua.item.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.kuilunfuzhe.monvhua.network.secret.SecretPackets;
import com.kuilunfuzhe.monvhua.network.secret.SecretPackets.Result;

class SecretConfigTest {
    @Test
    void changesRemainDraftsUntilExplicitWriteAndPreserveAllStages(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var received = new SecretConfig();
        received.setStage(1, 8, 0.25);
        received.setStage(7, -1, 1.0);
        received.write(file);
        var draft = received.copy();
        draft.setStage(1, 15, 0.0);
        assertEquals(8, received.getRange(1));
        assertEquals(0.25, received.getProbability(1));
        assertEquals(8, SecretConfig.fromJson(Files.readString(file)).getRange(1));
        SecretConfig.update(file, draft.editJson(received));
        var saved = SecretConfig.fromJson(Files.readString(file));
        assertEquals(15, saved.getRange(1));
        assertEquals(0.0, saved.getProbability(1));
        assertEquals(-1, saved.getRange(7));
        assertEquals(1.0, saved.getProbability(7));
    }

    @Test
    void conflictingSaveRetainsDraftAndMergesOnlyLocallyChangedFields(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var base = SecretConfig.read(file, true);
        var editor = openEditor(base);
        editor.setRangeText(1, "12");
        editor.setRangeText(2, "016");

        var second = base.copy();
        second.setStage(1, 18, 0.75);
        second.setStage(2, 25, 0.66);
        var latest = SecretConfig.update(file, second.editJson(base));
        editor.receive(reply(0, Result.CURRENT, latest));

        var request = editor.submit(2);
        var conflict = assertThrows(SecretConfig.ConflictException.class, () -> SecretConfig.update(file, request.json()));
        editor.receive(reply(request.requestId(), Result.CONFLICT, conflict.current()));
        assertEquals("12", editor.rangeText(1));
        assertEquals("016", editor.rangeText(2));
        assertEquals(18, SecretConfig.read(file, false).getRange(1));

        editor.mergeLatest();
        assertEquals("12", editor.rangeText(1));
        assertEquals("0.75", editor.probabilityText(1));
        var saved = SecretConfig.update(file, editor.submit(3).json());
        assertEquals(12, saved.getRange(1));
        assertEquals(0.75, saved.getProbability(1));
        assertEquals(25, saved.getRange(2));
        assertEquals(0.66, saved.getProbability(2));
    }

    @Test
    void unreadableStagesCannotBeOverwrittenWithDefaultsAndRepairIsPickedUp(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var valid = new SecretConfig();
        assertThrows(JsonParseException.class, () -> SecretConfig.update(file, "{}"));
        assertEquals(8, SecretConfig.read(file, false).getRange(1));
        assertFalse(Files.exists(file));
        for (var invalid : List.of("{", "null", "{}", "{\"stages\":[{\"range\":9,\"probability\":\"bad\"}]}")) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> SecretConfig.update(file, valid.editJson(valid)));
            assertEquals(invalid, Files.readString(file));
        }
        valid.setStage(3, 23, 0.55);
        valid.write(file);
        assertEquals(23, SecretConfig.read(file, true).getRange(3));
    }

    @Test
    void failedReadAndPermissionRejectionLeaveTheOriginalBaseAvailableForRetry(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var base = SecretConfig.read(file, true);
        var editor = openEditor(base);
        editor.setRangeText(1, "015");
        var first = editor.submit(2);

        Files.writeString(file, "{");
        assertThrows(IOException.class, () -> SecretConfig.update(file, first.json()));
        editor.receive(reply(first.requestId(), Result.IO_ERROR, null));
        assertEquals("015", editor.rangeText(1));
        assertEquals("{", Files.readString(file));

        base.write(file);
        var denied = editor.submit(3);
        editor.receive(reply(denied.requestId(), Result.DENIED, null));
        assertFalse(editor.canEdit());
        assertEquals("015", editor.rangeText(1));
        assertEquals(8, SecretConfig.read(file, false).getRange(1));

        var reload = editor.request(4);
        editor.receive(reply(reload.requestId(), Result.CURRENT, base));
        assertTrue(editor.canEdit());
        var retry = editor.submit(5);
        var saved = SecretConfig.update(file, retry.json());
        editor.receive(reply(retry.requestId(), Result.SAVED, saved));
        assertEquals(15, SecretConfig.read(file, false).getRange(1));
        assertEquals("15", editor.rangeText(1));
    }

    @Test
    void aBroadcastAndAStaleReadCannotUnlockTheReadOnlyPage() {
        var editor = new SecretConfigEditor();
        var current = new SecretConfig();
        var request = editor.request(2);
        assertTrue(editor.receive(reply(request.requestId(), Result.READ_ONLY, current)));
        assertFalse(editor.canEdit());

        current.setStage(1, 12, 0.5);
        assertTrue(editor.receive(reply(0, Result.CURRENT, current)));
        assertEquals(12, editor.latest().getRange(1));
        assertFalse(editor.receive(reply(1, Result.CURRENT, current)));
        assertFalse(editor.canEdit());
    }

    @Test
    void failedAtomicReplaceLeavesTheDraftRetryable(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        Files.createDirectory(file);
        var blocker = file.resolve("blocker");
        Files.writeString(blocker, "keep");

        var base = SecretConfig.read(directory.resolve("missing.json"), false);
        var editor = openEditor(base);
        editor.setProbabilityText(1, ".9");
        var request = editor.submit(2);
        var draft = SecretConfig.parseUpdate(request.json(), base);

        assertThrows(IOException.class, () -> draft.write(file));
        editor.receive(reply(request.requestId(), Result.IO_ERROR, null));
        assertEquals("keep", Files.readString(blocker));
        assertEquals(".9", editor.probabilityText(1));

        Files.delete(blocker);
        Files.delete(file);
        base.write(file);
        var saved = SecretConfig.update(file, editor.submit(3).json());
        assertEquals(0.9, saved.getProbability(1));
    }

    @Test
    void savedReplyPreservesIncompleteAndRevertedTextFromLaterEdits(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var base = SecretConfig.read(file, true);
        var editor = openEditor(base);
        editor.setRangeText(1, "15");
        var first = editor.submit(2);
        var saved = SecretConfig.update(file, first.json());

        editor.setRangeText(1, "8");
        editor.setProbabilityText(1, ".");
        editor.receive(reply(first.requestId(), Result.SAVED, saved));
        assertThrows(NumberFormatException.class, () -> editor.validateStage(1));
        assertEquals(".", editor.probabilityText(1));
        assertEquals("8", editor.rangeText(1));

        editor.setProbabilityText(1, ".55");
        editor.validateStage(1);
        var next = SecretConfig.update(file, editor.submit(3).json());
        assertEquals(8, next.getRange(1));
        assertEquals(0.55, next.getProbability(1));
    }

    @Test
    void lateRepliesCannotCompleteAnotherRequestOrReplaceTheNewDraft(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var base = SecretConfig.read(file, true);
        var previous = base.copy();
        previous.setStage(2, 62, 0.25);
        var editor = new SecretConfigEditor();
        var load = editor.request(2);
        assertFalse(editor.receive(reply(1, Result.SAVED, previous)));
        assertTrue(editor.receive(reply(load.requestId(), Result.CURRENT, base)));

        editor.setRangeText(1, "18");
        var save = editor.submit(3);
        assertFalse(editor.receive(reply(load.requestId(), Result.CURRENT, previous)));
        assertTrue(editor.waiting());
        var saved = SecretConfig.update(file, save.json());
        assertEquals(18, saved.getRange(1));
        assertEquals(base.getRange(2), saved.getRange(2));
    }

    @Test
    void negativeZeroSurvivesRoundTripWithoutCausingAPermanentConflict(@TempDir Path directory) throws IOException {
        var file = directory.resolve("secret.json");
        var defaults = SecretConfig.read(file, true);
        Files.writeString(file, defaults.toJson().replace("0.25", "-0.0"));
        var received = SecretConfig.fromJson(SecretConfig.read(file, false).toJson());
        var draft = received.copy();
        draft.setStage(2, 22, -0.0D);
        var saved = SecretConfig.update(file, draft.editJson(received));
        assertEquals(0D, saved.getProbability(1));
        assertEquals(0D, saved.getProbability(2));
        var next = SecretConfig.fromJson(saved.toJson());
        next.setStage(3, 33, 0.25D);
        assertEquals(33, SecretConfig.update(file, next.editJson(draft)).getRange(3));
    }

    @Test
    void partialAndNonFiniteEditsCannotReplaceTheOtherStagesWithDefaults() {
        var draft = new SecretConfig();
        assertThrows(JsonParseException.class, () -> SecretConfig.parseUpdate(draft.toJson(), draft));
        var json = JsonParser.parseString(draft.editJson(draft)).getAsJsonObject();
        var partialBase = json.deepCopy();
        partialBase.getAsJsonArray("base").remove(6);
        assertThrows(JsonParseException.class, () -> SecretConfig.parseUpdate(partialBase.toString(), draft));
        var stages = json.getAsJsonArray("stages");
        for (var invalid : List.of("null", "{}", "{\"range\":4}", "{\"probability\":0.5}",
                "{\"range\":1,\"probability\":\"not a number\"}", "{\"range\":\"invalid\",\"probability\":0.25}",
                "{\"range\":1,\"probability\":1e400}", "{\"range\":-2,\"probability\":0.5}")) {
            stages.set(6, JsonParser.parseString(invalid));
            assertThrows(JsonParseException.class, () -> SecretConfig.parseUpdate(json.toString(), draft));
        }
        stages.remove(6);
        assertThrows(JsonParseException.class, () -> SecretConfig.parseUpdate(json.toString(), draft));
        assertThrows(NumberFormatException.class, () -> draft.setStage(2, 33, Double.NaN));
        assertEquals(10, draft.getRange(2));
    }

    private static SecretConfigEditor openEditor(SecretConfig base) {
        var editor = new SecretConfigEditor();
        var request = editor.request(1);
        editor.receive(reply(request.requestId(), Result.CURRENT, base));
        return editor;
    }

    private static SecretPackets.ConfigS2C reply(long id, Result result, SecretConfig config) {
        return new SecretPackets.ConfigS2C(id, result, config == null ? "" : config.toJson());
    }
}
