package com.kuilunfuzhe.monvhua.item.config;

import java.util.Objects;

import com.kuilunfuzhe.monvhua.network.secret.SecretPackets;

/** The secret page's draft and one outstanding request, owned by the UI thread. */
public final class SecretConfigEditor {
    private static final int STAGES = SecretConfig.STAGES;
    private static final int PROBABILITIES = STAGES;

    private final String[] edits = new String[2 * STAGES];
    private SecretConfig base;
    private SecretConfig latest;
    private Pending pending;
    private boolean editable;

    public boolean canEdit() {
        return editable;
    }

    public SecretConfig base() {
        return base;
    }

    public SecretConfig latest() {
        return latest;
    }

    public boolean hasConflict() {
        return base != latest && !base.sameValues(latest);
    }

    public boolean waiting() {
        return pending != null;
    }

    public boolean hasEdits() {
        for (String edit : edits) {
            if (edit != null) {
                return true;
            }
        }
        return false;
    }

    public String rangeText(int stage) {
        String edit = edits[stage - 1];
        return edit != null ? edit : Integer.toString(base.getRange(stage));
    }

    public String probabilityText(int stage) {
        String edit = edits[PROBABILITIES + stage - 1];
        return edit != null ? edit : Double.toString(base.getProbability(stage));
    }

    public void setRangeText(int stage, String text) {
        edits[stage - 1] = !saving() && text.equals(Integer.toString(base.getRange(stage))) ? null : text;
    }

    public void setProbabilityText(int stage, String text) {
        edits[PROBABILITIES + stage - 1] = !saving() && text.equals(Double.toString(base.getProbability(stage))) ? null : text;
    }

    public void validateStage(int stage) {
        readStage(stage, null);
    }

    public SecretPackets.RequestConfigC2S request(long requestId) {
        pending = new Pending(requestId, null);
        return new SecretPackets.RequestConfigC2S(requestId);
    }

    public SecretPackets.UpdateConfigC2S submit(long requestId) {
        String json = draft().editJson(base);
        pending = new Pending(requestId, edits.clone());
        return new SecretPackets.UpdateConfigC2S(requestId, json);
    }

    public boolean sendFailed(long requestId) {
        if (!matches(requestId)) {
            return false;
        }
        pending = null;
        return true;
    }

    public boolean receive(SecretPackets.ConfigS2C packet) {
        if (packet.requestId() == 0) {
            if (base == null) {
                return false;
            }
            acceptCurrent(SecretConfig.fromJson(packet.json()));
            return true;
        }
        if (!matches(packet.requestId())) {
            return false;
        }
        switch (packet.result()) {
            case CURRENT, READ_ONLY -> {
                // Only a matching read reply carries this player's permission, never a broadcast.
                acceptCurrent(SecretConfig.fromJson(packet.json()));
                editable = packet.result() == SecretPackets.Result.CURRENT;
            }
            case SAVED -> acceptSaved(SecretConfig.fromJson(packet.json()));
            case CONFLICT -> latest = SecretConfig.fromJson(packet.json());
            case DENIED -> editable = false;
            case IO_ERROR, INVALID -> {
                // A rejected request has not changed the base or the edits.
            }
        }
        pending = null;
        return true;
    }

    public void mergeLatest() {
        var draft = draft();
        for (int stage = 1; stage <= STAGES; stage++) {
            if (draft.getRange(stage) == base.getRange(stage)) {
                edits[stage - 1] = null;
            }
            if (draft.getProbability(stage) == base.getProbability(stage)) {
                edits[PROBABILITIES + stage - 1] = null;
            }
        }
        base = latest;
    }

    private void acceptCurrent(SecretConfig current) {
        latest = current;
        if (!saving() && !hasEdits()) {
            base = current;
        }
    }

    private void acceptSaved(SecretConfig saved) {
        for (int i = 0; i < edits.length; i++) {
            if (Objects.equals(edits[i], pending.submitted[i])) {
                edits[i] = null;
            }
        }
        base = saved;
        latest = saved;
    }

    private boolean matches(long requestId) {
        return pending != null && pending.requestId == requestId;
    }

    private boolean saving() {
        return pending != null && pending.submitted != null;
    }

    private SecretConfig draft() {
        var draft = base.copy();
        for (int stage = 1; stage <= STAGES; stage++) {
            readStage(stage, draft);
        }
        return draft;
    }

    private void readStage(int stage, SecretConfig draft) {
        String rangeText = edits[stage - 1];
        String probabilityText = edits[PROBABILITIES + stage - 1];
        if (rangeText == null && probabilityText == null) {
            return;
        }
        try {
            int range = rangeText == null ? base.getRange(stage) : Integer.parseInt(rangeText.trim());
            double probability = probabilityText == null ? base.getProbability(stage) : Double.parseDouble(probabilityText.trim());
            if (draft == null) {
                SecretConfig.validateStage(range, probability);
            } else {
                draft.setStage(stage, range, probability);
            }
        } catch (NumberFormatException e) {
            throw new NumberFormatException("窃密第 " + stage + " 阶段：范围须为不小于 -1 的整数，概率须在 0 到 1 之间。");
        }
    }

    private record Pending(long requestId, String[] submitted) {}
}
