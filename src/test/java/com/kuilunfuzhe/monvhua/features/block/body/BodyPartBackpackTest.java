package com.kuilunfuzhe.monvhua.features.block.body;

import net.minecraft.SharedConstants;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyPartBackpackTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void onlyAllowsOmittingNonTorsoBackpacksThatAreEmptyInBothSources() {
        var live = NonNullList.withSize(9, ItemStack.EMPTY);
        assertTrue(BodyPartBackpack.canDiscard(CustomData.EMPTY, live));

        var part = new ItemStack(Items.STICK);
        assertTrue(BodyPartBackpack.write(part, live, NbtOps.INSTANCE));
        var empty = part.get(DataComponents.CUSTOM_DATA);
        assertTrue(BodyPartBackpack.canDiscard(empty, null));

        live.set(8, new ItemStack(Items.DIAMOND, 3));
        assertFalse(BodyPartBackpack.canDiscard(empty, live));
        assertTrue(BodyPartBackpack.write(part, live, NbtOps.INSTANCE));
        live.set(8, ItemStack.EMPTY);
        assertFalse(BodyPartBackpack.canDiscard(part.get(DataComponents.CUSTOM_DATA), live));
    }

    @Test
    void splittingLegacyBodyWithoutStoredOrLiveItemsCreatesUsableEmptyTorsoBackpack() {
        var combinedData = new CompoundTag();
        combinedData.putString("local_skin", "ema");
        var transfer = BodyPartBackpack.readForSplit(combinedData, null, NbtOps.INSTANCE);
        assertNotNull(transfer);

        var torso = new ItemStack(Items.STICK);
        assertTrue(BodyPartBackpack.write(torso, transfer, NbtOps.INSTANCE));
        var stored = torso.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        var reopened = BodyPartBackpack.read(stored, NbtOps.INSTANCE);
        assertNotNull(reopened);
        assertEquals(9, reopened.size());
        assertTrue(reopened.stream().allMatch(ItemStack::isEmpty));
    }

    @Test
    void splittingPrefersLiveItemsWhetherStoredItemsAreAbsentOrStale() {
        var live = NonNullList.withSize(9, ItemStack.EMPTY);
        var diamonds = new ItemStack(Items.DIAMOND, 3);
        live.set(8, diamonds);
        var transfer = BodyPartBackpack.readForSplit(new CompoundTag(), live, NbtOps.INSTANCE);
        assertNotNull(transfer);
        assertTrue(ItemStack.matches(diamonds, transfer.get(8)));

        var stored = NonNullList.withSize(9, ItemStack.EMPTY);
        stored.set(0, new ItemStack(Items.STICK));
        var combined = new ItemStack(Items.STICK);
        assertTrue(BodyPartBackpack.write(combined, stored, NbtOps.INSTANCE));
        var combinedData = combined.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        transfer = BodyPartBackpack.readForSplit(combinedData, live, NbtOps.INSTANCE);
        assertNotNull(transfer);
        assertTrue(transfer.get(0).isEmpty());
        assertTrue(ItemStack.matches(diamonds, transfer.get(8)));
    }

    @Test
    void rejectsUnreadableBackpacksDuringSplitOrMerge() {
        var data = new CompoundTag();
        data.putString(BodyPartBackpack.KEY, "not a list");
        assertFalse(BodyPartBackpack.canDiscard(CustomData.of(data), null));
        assertNull(BodyPartBackpack.readForSplit(data, null, NbtOps.INSTANCE));

        var items = new ListTag();
        var invalid = new CompoundTag();
        invalid.putString("id", "missing:removed_item");
        items.add(invalid);
        data.put(BodyPartBackpack.KEY, items);
        var live = NonNullList.withSize(9, ItemStack.EMPTY);
        assertFalse(BodyPartBackpack.canDiscard(CustomData.of(data), live));
        live.set(8, new ItemStack(Items.DIAMOND));
        assertNull(BodyPartBackpack.readForSplit(data, live, NbtOps.INSTANCE));

        items.clear();
        for (int slot = 0; slot < 10; slot++) {
            items.add(new CompoundTag());
        }
        live.set(8, ItemStack.EMPTY);
        assertFalse(BodyPartBackpack.canDiscard(CustomData.of(data), live));
        assertNull(BodyPartBackpack.readForSplit(data, null, NbtOps.INSTANCE));
    }

    @Test
    void serializedTransferKeepsSlotPositionsWithoutSharingMutableStacks() {
        var live = NonNullList.withSize(9, ItemStack.EMPTY);
        var diamonds = new ItemStack(Items.DIAMOND, 3);
        live.set(8, diamonds);
        var destination = new ItemStack(Items.STICK);
        assertTrue(BodyPartBackpack.write(destination, live, NbtOps.INSTANCE));

        var data = destination.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        var restored = BodyPartBackpack.readForSplit(data, null, NbtOps.INSTANCE);
        assertNotNull(restored);
        for (int slot = 0; slot < 8; slot++) {
            assertTrue(restored.get(slot).isEmpty());
        }
        diamonds.setCount(1);
        assertTrue(ItemStack.matches(new ItemStack(Items.DIAMOND, 3), restored.get(8)));
    }
}
