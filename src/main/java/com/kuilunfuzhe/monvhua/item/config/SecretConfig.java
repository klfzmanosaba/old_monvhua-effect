package com.kuilunfuzhe.monvhua.item.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ConcurrentModificationException;

public class SecretConfig {
    static final int STAGES = 7;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public StageConfig[] stages;

    public static class StageConfig {
        /** 窃密作用范围（格） */
        public int range = 10;
        /** 窃密触发概率 (0.0–1.0) */
        public double probability = 0.5D;
    }

    public SecretConfig() {
        stages = new StageConfig[STAGES];
        for (int i = 0; i < STAGES; i++) {
            stages[i] = new StageConfig();
        }
    }

    public static SecretConfig read(boolean initialize) throws IOException {
        return read(configPath(), initialize);
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("secret.json");
    }

    public static SecretConfig update(String json) throws IOException {
        return update(configPath(), json);
    }

    static SecretConfig update(Path path, String json) throws IOException {
        // Read again at commit time: a broken file is never permission to overwrite it with defaults.
        SecretConfig current = read(path, false);
        SecretConfig config = parseUpdate(json, current);
        config.write(path);
        return config;
    }

    public static final class ConflictException extends ConcurrentModificationException {
        private final SecretConfig current;

        private ConflictException(SecretConfig current) {
            super("Secret configuration changed during editing");
            this.current = current;
        }

        public SecretConfig current() {
            return current;
        }
    }

    // The required base travels only in the edit packet, never in secret.json.
    private record Update(Values[] stages, Values[] base) {}

    private record Values(Integer range, Double probability) {}

    private Values[] values() {
        var values = new Values[STAGES];
        for (int i = 0; i < STAGES; i++) {
            values[i] = new Values(stages[i].range, stages[i].probability);
        }
        return values;
    }

    public String editJson(SecretConfig base) {
        return GSON.toJson(new Update(values(), base.values()));
    }

    static SecretConfig parseUpdate(String json, SecretConfig current) {
        Update update;
        try {
            update = GSON.fromJson(json, Update.class);
        } catch (NumberFormatException e) {
            throw new JsonParseException("Invalid number in secret configuration", e);
        }
        if (update == null || update.stages == null || update.stages.length != STAGES
                || update.base == null || update.base.length != STAGES) {
            throw new JsonParseException("Expected complete secret draft and base configurations");
        }

        SecretConfig draft = decode(update.stages);
        boolean changed = false;
        for (int i = 0; i < STAGES; i++) {
            var base = requireStage(update.base, i);
            var actual = current.stages[i];
            if (actual.range != base.range || actual.probability != base.probability) {
                changed = true;
            }
        }
        if (changed) {
            throw new ConflictException(current);
        }
        return draft;
    }

    private static Values requireStage(Values[] values, int i) {
        var stage = values[i];
        if (stage == null || stage.range == null || stage.range < -1 || stage.probability == null
                || !Double.isFinite(stage.probability) || stage.probability < 0 || stage.probability > 1) {
            throw new JsonParseException("Invalid secret configuration at stage " + (i + 1));
        }
        return stage;
    }

    private static SecretConfig decode(Values[] values) {
        SecretConfig config = values.length == STAGES ? new SecretConfig() : createDefault();
        for (int i = 0; i < values.length; i++) {
            var stage = requireStage(values, i);
            config.stages[i].range = stage.range;
            config.stages[i].probability = Math.max(0.0D, stage.probability);
        }
        return config;
    }

    static SecretConfig read(Path path, boolean initialize) throws IOException {
        try (var reader = Files.newBufferedReader(path)) {
            var stored = GSON.fromJson(reader, Update.class);
            // Older files can have fewer stages; any stage that is present must be readable in full.
            if (stored == null || stored.stages == null || stored.stages.length == 0 || stored.stages.length > STAGES) {
                throw new JsonParseException("Missing or unsupported secret stages");
            }
            return decode(stored.stages);
        } catch (NoSuchFileException absent) {
            var defaults = createDefault();
            if (initialize) {
                defaults.write(path);
            }
            return defaults;
        } catch (JsonParseException | NumberFormatException e) {
            throw new IOException("Cannot read secret.json", e);
        }
    }

    boolean sameValues(SecretConfig other) {
        for (int i = 0; i < STAGES; i++) {
            var stage = stages[i];
            var otherStage = other.stages[i];
            if (stage.range != otherStage.range || stage.probability != otherStage.probability) {
                return false;
            }
        }
        return true;
    }

    public SecretConfig copy() {
        var copy = new SecretConfig();
        for (int i = 0; i < STAGES; i++) {
            copy.stages[i].range = stages[i].range;
            copy.stages[i].probability = stages[i].probability;
        }
        return copy;
    }

    private static SecretConfig createDefault() {
        SecretConfig config = new SecretConfig();
        int[] ranges = {8, 16, 32, 64, 128, 256, -1};
        double[] probs = {0.25D, 0.33D, 0.50D, 0.66D, 0.75D, 0.80D, 1.00D};
        for (int i = 0; i < STAGES; i++) {
            config.stages[i].range = ranges[i];
            config.stages[i].probability = probs[i];
        }
        return config;
    }

    void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "secret-", ".tmp");
        try {
            Files.writeString(temp, toJson());
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static SecretConfig fromJson(String json) {
        var stored = GSON.fromJson(json, Update.class);
        if (stored == null || stored.stages == null || stored.stages.length != STAGES) {
            throw new JsonParseException("Expected a complete secret configuration");
        }
        return decode(stored.stages);
    }

    public int getRange(int stage) { return stages[stage - 1].range; }
    public double getProbability(int stage) { return stages[stage - 1].probability; }

    // The GUI edits a draft, including in single-player. Only the server may persist it.
    public void setStage(int stage, int range, double probability) {
        validateStage(range, probability);
        stages[stage - 1].range = range;
        stages[stage - 1].probability = Math.max(0.0D, probability);
    }

    static void validateStage(int range, double probability) {
        if (range < -1 || !Double.isFinite(probability) || probability < 0 || probability > 1) {
            throw new NumberFormatException("Invalid secret range or probability");
        }
    }
}