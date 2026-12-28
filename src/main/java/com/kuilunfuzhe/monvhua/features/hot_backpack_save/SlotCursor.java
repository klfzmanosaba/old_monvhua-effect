package com.kuilunfuzhe.monvhua.features.hot_backpack_save;

import java.util.UUID;

import net.minecraft.world.item.ItemStack;

/** The editor's cursor is virtual. Only an acknowledged slot change can transfer items to or from it. */
final class SlotCursor {
    private static long sequence;
    // Only the UI thread edits the cursor. Minecraft renders its last committed stack on the render thread.
    private volatile ItemStack held = ItemStack.EMPTY;
    private Pending pending;
    private UndoPoint undoPoint;

    private sealed interface Pending permits Edit, Undo {
        long id();
    }

    record Edit(long id, ItemStack slot, ItemStack cursor) implements Pending {}

    record Undo(long id, UUID token) implements Pending {}

    private record UndoPoint(UUID token, ItemStack cursor) {}

    ItemStack held() {
        return held;
    }

    boolean busy() {
        return pending != null;
    }

    void pick(ItemStack stack) {
        if (!busy()) {
            undoPoint = null;
            held = stack;
        }
    }

    Edit begin(ItemStack slot, boolean right) {
        if (busy()) {
            return null;
        }
        if (held.isEmpty()) {
            if (slot.isEmpty()) {
                return null;
            }
            int take = right ? (slot.getCount() + 1) / 2 : slot.getCount();
            return beginEdit(slot.copyWithCount(slot.getCount() - take), slot.copyWithCount(take));
        } else if (slot.isEmpty()) {
            int place = right ? 1 : held.getCount();
            return beginEdit(held.copyWithCount(place), held.copyWithCount(held.getCount() - place));
        } else if (ItemStack.isSameItemSameComponents(slot, held)) {
            int move = Math.min(right ? 1 : held.getCount(), slot.getMaxStackSize() - slot.getCount());
            if (move <= 0) {
                return null;
            }
            return beginEdit(slot.copyWithCount(slot.getCount() + move), held.copyWithCount(held.getCount() - move));
        } else if (!right) {
            return beginEdit(held, slot.copy());
        }
        return null;
    }

    private Edit beginEdit(ItemStack slot, ItemStack cursor) {
        var edit = new Edit(++sequence, slot, cursor);
        pending = edit;
        return edit;
    }

    Undo beginUndo(boolean restoreCursor) {
        if (busy()) {
            return null;
        }
        var undo = new Undo(++sequence, restoreCursor && undoPoint != null ? undoPoint.token() : null);
        pending = undo;
        return undo;
    }

    boolean finish(long id, boolean accepted, UUID token) {
        if (pending == null || pending.id() != id) {
            return false;
        }
        if (accepted) {
            if (pending instanceof Edit edit) {
                undoPoint = token == null ? null : new UndoPoint(token, held);
                held = edit.cursor();
            } else if (pending instanceof Undo undo && token != null && token.equals(undo.token())) {
                held = undoPoint.cursor();
                undoPoint = null;
            }
        }
        pending = null;
        return true;
    }
}
