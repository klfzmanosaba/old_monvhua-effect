package com.kuilunfuzhe.monvhua.features.block.body;

import com.mojang.serialization.DynamicOps;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/** Shared by placed parts and bound forensic displays. Slots are positional, including empty ones. */
public final class BodyPartBackpack {
    public static final String KEY = "body_part_inv_items";
    private static final int SIZE = 9;

    private BodyPartBackpack() {
    }

    /** Returns null for absent or unreadable contents. Never overwrite an unreadable list with empty slots. */
    public static NonNullList<ItemStack> read(CompoundTag data, DynamicOps<Tag> ops) {
        return read(data, null, ops);
    }

    /** Legacy bodies without a saved list still split into a torso with a backpack. */
    static NonNullList<ItemStack> readForSplit(CompoundTag data, NonNullList<ItemStack> live, DynamicOps<Tag> ops) {
        if (!data.contains(KEY)) {
            return live != null ? live : NonNullList.withSize(SIZE, ItemStack.EMPTY);
        }
        return read(data, live, ops);
    }

    private static NonNullList<ItemStack> read(CompoundTag data, NonNullList<ItemStack> live, DynamicOps<Tag> ops) {
        if (!(data.get(KEY) instanceof ListTag items) || items.size() > SIZE) {
            return null;
        }
        var inventory = live != null ? live : NonNullList.withSize(SIZE, ItemStack.EMPTY);
        for (int i = 0; i < items.size(); i++) {
            var item = items.getCompound(i).orElse(null);
            if (item == null) {
                return null;
            }
            if (!item.isEmpty()) {
                var stack = ItemStack.CODEC.parse(ops, item).result().orElse(ItemStack.EMPTY);
                if (stack.isEmpty()) {
                    return null;
                }
                if (live == null) {
                    inventory.set(i, stack);
                }
            }
        }
        return inventory;
    }

    /** Merge has no destination for a non-torso backpack. Reject any payload other than known empty slots. */
    static boolean canDiscard(CustomData data, NonNullList<ItemStack> inventory) {
        if (inventory != null) {
            for (ItemStack stack : inventory) {
                if (!stack.isEmpty()) {
                    return false;
                }
            }
        }
        if (!data.contains(KEY)) {
            return true;
        }
        if (!(data.copyTag().get(KEY) instanceof ListTag items) || items.size() > SIZE) {
            return false;
        }
        for (Tag slot : items) {
            if (!(slot instanceof CompoundTag item) || !item.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    static boolean write(ItemStack stack, NonNullList<ItemStack> inventory, DynamicOps<Tag> ops) {
        ListTag items = encode(inventory, ops);
        if (items == null) {
            return false;
        }
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.put(KEY, items));
        return true;
    }

    private static ListTag encode(NonNullList<ItemStack> inventory, DynamicOps<Tag> ops) {
        ListTag items = new ListTag();
        for (ItemStack item : inventory) {
            if (item.isEmpty()) {
                items.add(new CompoundTag());
            } else if (ItemStack.CODEC.encodeStart(ops, item).result().orElse(null) instanceof CompoundTag encoded) {
                items.add(encoded);
            } else {
                return null;
            }
        }
        return items;
    }
}
