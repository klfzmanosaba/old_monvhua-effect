package com.kuilunfuzhe.monvhua.features.block.body;

import com.mojang.serialization.DynamicOps;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.Objects;
import java.util.function.Supplier;

final class BodyPartAppearance {
    private static final String PARTS = "body_part_appearances";
    private static final String ITEM_NAME = "item_name";
    // An absent field inherits the item's default name; this marker removes it.
    private static final ByteTag REMOVED_ITEM_NAME = ByteTag.valueOf(true);
    private static final String LOCAL_SKIN = "local_skin";
    private static final String ARM_MODEL = "arm_model";

    private BodyPartAppearance() {
    }

    static boolean capture(CompoundTag parts, String part, ItemStack stack, DynamicOps<Tag> ops) {
        CompoundTag appearance = new CompoundTag();
        Component name = stack.get(DataComponents.CUSTOM_NAME);
        if (name != null) {
            var encoded = ComponentSerialization.CODEC.encodeStart(ops, name).result();
            if (encoded.isEmpty()) {
                return false;
            }
            appearance.put("name", encoded.get());
        }
        Component itemName = stack.get(DataComponents.ITEM_NAME);
        if (!Objects.equals(itemName, stack.getPrototype().get(DataComponents.ITEM_NAME))) {
            if (itemName == null) {
                appearance.put(ITEM_NAME, REMOVED_ITEM_NAME);
            } else {
                var encoded = ComponentSerialization.CODEC.encodeStart(ops, itemName).result();
                if (encoded.isEmpty()) {
                    return false;
                }
                appearance.put(ITEM_NAME, encoded.get());
            }
        }
        ResolvableProfile profile = stack.get(DataComponents.PROFILE);
        if (profile != null) {
            var encoded = ResolvableProfile.CODEC.encodeStart(ops, profile).result();
            if (encoded.isEmpty()) {
                return false;
            }
            appearance.put("profile", encoded.get());
        }
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null) {
            CompoundTag root = data.copyTag();
            if (!hasValidLocalSkin(root)) {
                return false;
            }
            copyField(root, appearance, LOCAL_SKIN);
            copyField(root, appearance, ARM_MODEL);
        }
        parts.put(part, appearance);
        return true;
    }

    static void combine(ItemStack combined, ItemStack torso, CompoundTag parts) {
        CompoundTag root = combined.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        copySkinForDisplay(combined, root, torso, parts.getCompoundOrEmpty("torso"));
        // The combined renderer has one arm model. Do not widen an explicitly slim arm.
        if ("slim".equals(parts.getCompoundOrEmpty("left_arm").getStringOr(ARM_MODEL, ""))
                || "slim".equals(parts.getCompoundOrEmpty("right_arm").getStringOr(ARM_MODEL, ""))) {
            root.putString(ARM_MODEL, "slim");
        }
        root.put(PARTS, parts);
        combined.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
    }

    static void copyForPlacement(ItemStack placed, ItemStack original, CompoundTag originalData) {
        CompoundTag root = placed.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        copySkinForDisplay(placed, root, original, originalData);
        copyField(originalData, root, PARTS);
        placed.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
    }

    static boolean restore(ItemStack stack, ItemStack combined, CompoundTag combinedData, String part,
            Supplier<Component> legacyName, DynamicOps<Tag> ops) {
        if (!combinedData.contains(PARTS)) {
            if (!hasValidLocalSkin(combinedData)) {
                return false;
            }
            applySkinTags(stack, combinedData);
            ResolvableProfile profile = combined.get(DataComponents.PROFILE);
            if (!combinedData.contains(LOCAL_SKIN) && profile != null) {
                stack.set(DataComponents.PROFILE, profile);
            }
            stack.set(DataComponents.CUSTOM_NAME, legacyName.get());
            return true;
        }

        var saved = combinedData.getCompoundOrEmpty(PARTS).getCompound(part).orElse(null);
        if (saved == null || !hasValidLocalSkin(saved)) {
            return false;
        }
        // An empty slot is intentional: the part had no saved name or skin override.
        Component customName = null;
        if (saved.contains("name")) {
            customName = ComponentSerialization.CODEC.parse(ops, saved.get("name")).result().orElse(null);
            if (customName == null) {
                return false;
            }
        }
        Tag savedItemName = saved.get(ITEM_NAME);
        Component itemName = null;
        if (savedItemName != null && !REMOVED_ITEM_NAME.equals(savedItemName)) {
            itemName = ComponentSerialization.CODEC.parse(ops, savedItemName).result().orElse(null);
            if (itemName == null) {
                return false;
            }
        }
        ResolvableProfile profile = null;
        if (saved.contains("profile")) {
            profile = ResolvableProfile.CODEC.parse(ops, saved.get("profile")).result().orElse(null);
            if (profile == null) {
                return false;
            }
        }
        if (customName != null) {
            stack.set(DataComponents.CUSTOM_NAME, customName);
        }
        if (itemName != null) {
            stack.set(DataComponents.ITEM_NAME, itemName);
        } else if (savedItemName != null) {
            stack.remove(DataComponents.ITEM_NAME);
        }
        if (profile != null) {
            stack.set(DataComponents.PROFILE, profile);
        }
        applySkinTags(stack, saved);
        return true;
    }

    private static boolean hasValidLocalSkin(CompoundTag source) {
        if (!source.contains(LOCAL_SKIN)) {
            return true;
        }
        String localSkin = source.getString(LOCAL_SKIN).orElse(null);
        // Match the path built by BodyPartSpecialModelRenderer, without restricting skin names to a list.
        return localSkin != null && ResourceLocation.tryBuild("monvhua", "textures/local_skin/" + localSkin + ".png") != null;
    }

    private static void copySkinForDisplay(ItemStack destination, CompoundTag target, ItemStack source, CompoundTag data) {
        ResolvableProfile profile = source.get(DataComponents.PROFILE);
        if (data.contains(LOCAL_SKIN)) {
            copyField(data, target, LOCAL_SKIN);
        } else if (profile != null) {
            target.remove(LOCAL_SKIN);
        }
        if (profile != null) {
            destination.set(DataComponents.PROFILE, profile);
        }
        copyField(data, target, ARM_MODEL);
    }

    private static void applySkinTags(ItemStack stack, CompoundTag source) {
        if (source.contains(LOCAL_SKIN) || source.contains(ARM_MODEL)) {
            CompoundTag target = new CompoundTag();
            copyField(source, target, LOCAL_SKIN);
            copyField(source, target, ARM_MODEL);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(target));
        }
    }

    private static void copyField(CompoundTag source, CompoundTag target, String key) {
        Tag value = source.get(key);
        if (value != null) {
            target.put(key, value.copy());
        }
    }
}
