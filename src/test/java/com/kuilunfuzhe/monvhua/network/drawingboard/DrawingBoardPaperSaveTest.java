package com.kuilunfuzhe.monvhua.network.drawingboard;

import com.kuilunfuzhe.monvhua.features.paint.PaintOverlayStore;
import com.kuilunfuzhe.monvhua.features.paint.PaintPaperStore;
import com.kuilunfuzhe.monvhua.item.paint.PaintPaperItem;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.kuilunfuzhe.monvhua.network.drawingboard.DrawingBoardPackets.PaperSaveResult.EMPTY_CANVAS;
import static com.kuilunfuzhe.monvhua.network.drawingboard.DrawingBoardPackets.PaperSaveResult.NO_PAPER;
import static com.kuilunfuzhe.monvhua.network.drawingboard.DrawingBoardPackets.PaperSaveResult.NO_SPACE;
import static com.kuilunfuzhe.monvhua.network.drawingboard.DrawingBoardPackets.PaperSaveResult.SAVED;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawingBoardPaperSaveTest {
    private static final int SELECTED = 7;
    private static final int BACKPACK = 12;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int INK = 0xC02480AB;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void savesOneFromFiveInMainHandBeforeOffhandAndBackpack() {
        Inventory inventory = inventory(false);
        ItemStack stack = paper(5);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Blank sketch sheets"));
        inventory.setItem(SELECTED, stack);
        inventory.setItem(Inventory.SLOT_OFFHAND, paper(1));
        inventory.setItem(BACKPACK, paper(1));
        PaintPaperStore store = new PaintPaperStore();

        assertEquals(SAVED, save(inventory, store));

        assertEquals(4, inventory.getItem(SELECTED).getCount());
        assertEquals("Blank sketch sheets", inventory.getItem(SELECTED).getHoverName().getString());
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(SELECTED)));
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(Inventory.SLOT_OFFHAND)));
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(BACKPACK)));
        assertEquals(INK, savedData(inventory.getItem(0), store).cells().getFirst().pixels()[0]);
    }

    @Test
    void activeSideSlotHasPriorityOverVanillaSelectionAndAcceptsItsOwnSinglePaper() {
        Inventory inventory = inventory(false);
        inventory.setItem(SELECTED, paper(5));
        var side = new SimpleContainer(2);
        side.setItem(1, paper(2));
        var hand = new DrawingBoardPackets.PaperSlot(side, 1);
        var store = new PaintPaperStore();
        assertEquals(SAVED, DrawingBoardPackets.saveCanvasToPaper(inventory, hand, Items.PAPER, 1, 1,
                () -> new int[] {INK}, () -> store));
        assertEquals(1, side.getItem(1).getCount());
        savedData(inventory.getItem(0), store);
        assertEquals(5, inventory.getItem(SELECTED).getCount());

        assertEquals(SAVED, DrawingBoardPackets.saveCanvasToPaper(inventory(true), hand, Items.PAPER, 1, 1,
                () -> new int[] {INK}, () -> store));
        savedData(side.getItem(1), store);
    }

    @Test
    void savesOneFromSixtyFourInBackpackWithoutTouchingOccupiedHands() {
        Inventory inventory = inventory(false);
        PaintPaperStore store = new PaintPaperStore();
        ItemStack finished = paper(1);
        PaintPaperStore.PaperData prior = PaintPaperItem.prepareSavedPaper(finished, "Earlier drawing", 1, List.of());
        ItemStack imported = importedPaper();
        inventory.setItem(SELECTED, finished.copy());
        inventory.setItem(Inventory.SLOT_OFFHAND, imported.copy());
        inventory.setItem(BACKPACK, paper(64));

        int size = PaintOverlayStore.SIZE;
        int width = size + 1;
        int[] canvas = new int[width * 2];
        Arrays.fill(canvas, WHITE);
        canvas[0] = INK;
        canvas[size] = 0x002480AB;
        canvas[width + size] = 0xFF008800;
        assertEquals(SAVED, DrawingBoardPackets.saveCanvasToPaper(inventory, new DrawingBoardPackets.PaperSlot(inventory, SELECTED), Items.PAPER, width, 2,
                () -> canvas, () -> store));

        assertEquals(63, inventory.getItem(BACKPACK).getCount());
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(BACKPACK)));
        assertTrue(ItemStack.matches(finished, inventory.getItem(SELECTED)));
        assertTrue(ItemStack.matches(imported, inventory.getItem(Inventory.SLOT_OFFHAND)));
        var saved = savedData(inventory.getItem(0), store);
        assertFalse(prior.id().equals(saved.id()));
        assertEquals(2, saved.size());
        assertEquals(2, saved.cells().size());
        var left = saved.cells().get(0);
        var right = saved.cells().get(1);
        assertEquals(0, left.x());
        assertEquals(0, left.y());
        assertEquals(1, right.x());
        assertEquals(0, right.y());
        int[] expectedLeft = new int[PaintOverlayStore.FACE_PIXELS];
        int[] expectedRight = new int[PaintOverlayStore.FACE_PIXELS];
        expectedLeft[0] = INK;
        expectedRight[size] = 0xFF008800;
        assertArrayEquals(expectedLeft, left.pixels());
        assertArrayEquals(expectedRight, right.pixels());
    }

    @Test
    void fullInventoryReplacesOneInPlaceAndSkipsStacksWhenNecessary() {
        Inventory inventory = inventory(true);
        inventory.setItem(SELECTED, paper(1));
        inventory.setItem(Inventory.SLOT_OFFHAND, paper(1));
        inventory.setItem(BACKPACK, paper(1));
        PaintPaperStore store = new PaintPaperStore();

        assertEquals(SAVED, save(inventory, store));
        savedData(inventory.getItem(SELECTED), store);
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(Inventory.SLOT_OFFHAND)));

        inventory.setItem(SELECTED, paper(5));
        assertEquals(SAVED, save(inventory, store));
        savedData(inventory.getItem(Inventory.SLOT_OFFHAND), store);
        assertFalse(PaintPaperItem.hasSavedGraffiti(inventory.getItem(BACKPACK)));

        assertEquals(SAVED, save(inventory, store));
        savedData(inventory.getItem(BACKPACK), store);
        assertEquals(5, inventory.getItem(SELECTED).getCount());
        assertTrue(inventory.getItem(0).is(Items.STONE));
    }

    @Test
    void fullBackpackAndAnEmptyOffhandDoNotConsumeOrStore() {
        Inventory inventory = inventory(true);
        inventory.setItem(BACKPACK, paper(64));
        PaintPaperStore store = new PaintPaperStore();

        assertEquals(NO_SPACE, save(inventory, store));

        assertEquals(64, inventory.getItem(BACKPACK).getCount());
        assertTrue(inventory.getItem(Inventory.SLOT_OFFHAND).isEmpty());
        assertFalse(store.isDirty());
    }

    @Test
    void completedAndImportedPapersAreNotBlank() {
        Inventory inventory = inventory(false);
        ItemStack finished = paper(1);
        PaintPaperItem.prepareSavedPaper(finished, "Earlier drawing", 1, List.of());
        ItemStack imported = importedPaper();
        inventory.setItem(SELECTED, finished.copy());
        inventory.setItem(Inventory.SLOT_OFFHAND, imported.copy());
        PaintPaperStore store = new PaintPaperStore();

        assertEquals(NO_PAPER, save(inventory, store));

        assertTrue(ItemStack.matches(finished, inventory.getItem(SELECTED)));
        assertTrue(ItemStack.matches(imported, inventory.getItem(Inventory.SLOT_OFFHAND)));
        assertTrue(inventory.getItem(0).isEmpty());
        assertFalse(store.isDirty());
    }

    @Test
    void whiteAndTransparentCanvasesLeavePaperAndStoreUntouched() {
        Inventory inventory = inventory(false);
        inventory.setItem(SELECTED, paper(5));
        PaintPaperStore store = new PaintPaperStore();

        for (int color : new int[] {WHITE, 0x002480AB}) {
            assertEquals(EMPTY_CANVAS, DrawingBoardPackets.saveCanvasToPaper(inventory, new DrawingBoardPackets.PaperSlot(inventory, SELECTED), Items.PAPER, 1, 1,
                    () -> new int[] {color}, () -> store));
            assertEquals(5, inventory.getItem(SELECTED).getCount());
            assertTrue(inventory.getItem(0).isEmpty());
            assertFalse(store.isDirty());
        }
    }

    private static Inventory inventory(boolean full) {
        Inventory inventory = new Inventory(null, new EntityEquipment());
        if (full) {
            for (int slot = 0; slot < inventory.getNonEquipmentItems().size(); slot++) {
                inventory.setItem(slot, new ItemStack(Items.STONE));
            }
        }
        return inventory;
    }

    private static ItemStack paper(int count) {
        return new ItemStack(Items.PAPER, count);
    }

    private static ItemStack importedPaper() {
        ItemStack stack = paper(1);
        CompoundTag data = new CompoundTag();
        data.putString("paint_paper_id", "b131e6b7-4e61-450c-af77-25268df792ae");
        data.putBoolean("paint_paper_imported_image", true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        return stack;
    }

    private static DrawingBoardPackets.PaperSaveResult save(Inventory inventory, PaintPaperStore store) {
        // The packet supplies the mod item; the exchange uses real stacks of a registered vanilla item here.
        return DrawingBoardPackets.saveCanvasToPaper(inventory, new DrawingBoardPackets.PaperSlot(inventory, SELECTED), Items.PAPER, 1, 1,
                () -> new int[] {INK}, () -> store);
    }

    private static PaintPaperStore.PaperData savedData(ItemStack stack, PaintPaperStore store) {
        assertEquals(1, stack.getCount());
        assertEquals("Drawing Board Paper", stack.getHoverName().getString());
        var data = stack.get(DataComponents.CUSTOM_DATA);
        assertNotNull(data);
        var paper = store.get(UUID.fromString(data.copyTag().getStringOr("paint_paper_id", "")));
        assertNotNull(paper);
        return paper;
    }
}
