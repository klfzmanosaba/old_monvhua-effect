package com.kuilunfuzhe.monvhua.features.block.body;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ResolvableProfile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BodyPartAppearanceTest {
    private static final List<String> PARTS = List.of("head", "torso", "left_arm", "right_arm", "left_leg", "right_leg");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void slimLocalAssemblyKeepsEveryNameAndStillRendersSlimAfterReload() {
        List<ItemStack> originals = parts();
        for (int i = 0; i < originals.size(); i++) {
            ItemStack original = originals.get(i);
            original.set(DataComponents.CUSTOM_NAME, Component.translatable("item.minecraft.player_head")
                    .withStyle(ChatFormatting.GOLD).append(Component.literal(" #" + i).withStyle(ChatFormatting.ITALIC)));
            setSkin(original, "ema", "slim");
        }
        ItemStack reloaded = reload(merge(originals));
        assertEquals("ema", data(reloaded).getStringOr("local_skin", ""));
        assertEquals("slim", data(reloaded).getStringOr("arm_model", ""));
        assertOriginalAppearances(originals, reloaded);
    }

    @Test
    void itemNameOverridesAndStyledCustomNamesRoundTripIndependently() {
        List<ItemStack> originals = parts();
        originals.get(0).set(DataComponents.ITEM_NAME, Component.literal("Named head").withStyle(ChatFormatting.AQUA));
        originals.get(1).set(DataComponents.ITEM_NAME, Component.literal("Torso base name").withStyle(ChatFormatting.GREEN));
        originals.get(1).set(DataComponents.CUSTOM_NAME, Component.literal("Torso display name")
                .withStyle(ChatFormatting.GOLD).append(Component.literal("!").withStyle(ChatFormatting.BOLD)));
        originals.get(2).remove(DataComponents.ITEM_NAME);

        ItemStack combined = reload(merge(originals));
        assertOriginalAppearances(originals, combined);
        CompoundTag saved = data(combined).getCompoundOrEmpty("body_part_appearances");
        assertTrue(saved.getCompound("right_leg").orElseThrow().isEmpty(), "The default name needs no saved override");
    }

    @Test
    void mixedProfilesAndRawOverridesSurviveLegacyPlacementWithoutCopyingPartPayloads() {
        List<ItemStack> originals = parts();
        ItemStack head = originals.get(0);
        head.set(DataComponents.PROFILE, profile("First", 1));
        head.set(DataComponents.CUSTOM_NAME, Component.literal("§6First").withStyle(ChatFormatting.UNDERLINE));
        ItemStack torso = originals.get(1);
        torso.set(DataComponents.CUSTOM_NAME, Component.literal("Torso"));
        setSkin(torso, "ema", "default");
        CustomData.update(DataComponents.CUSTOM_DATA, torso, tag -> tag.putString("unrelated_part_payload", "should not be saved"));
        ItemStack leftArm = originals.get(2);
        leftArm.set(DataComponents.PROFILE, profile("Second", 2));
        setSkin(leftArm, null, "slim");
        setSkin(originals.get(3), "pack/another-skin_1", "wide");
        setSkin(originals.get(4), null, "");

        ItemStack reloaded = reload(merge(originals));
        CompoundTag combinedData = data(reloaded);
        assertEquals("ema", combinedData.getStringOr("local_skin", ""));
        assertEquals("slim", combinedData.getStringOr("arm_model", ""));
        assertFalse(combinedData.toString().contains("unrelated_part_payload"));

        ItemStack placed = new ItemStack(Items.NETHERITE_SCRAP);
        setSkin(placed, "ema", null);
        BodyPartAppearance.copyForPlacement(placed, reloaded, combinedData);
        assertEquals("slim", data(placed).getStringOr("arm_model", ""));
        assertOriginalAppearances(originals, placed);
    }

    @Test
    void unreadableTorsoContentsAreNeverConvertedToEmptySlots() {
        var data = new CompoundTag();
        var items = new ListTag();
        data.put("body_part_inv_items", items);
        items.add(new CompoundTag());
        var diamond = new ItemStack(Items.DIAMOND, 3);
        items.add(ItemStack.CODEC.encodeStart(NbtOps.INSTANCE, diamond).getOrThrow());
        var valid = BodyPartBackpack.read(data, NbtOps.INSTANCE);
        assertTrue(valid.get(0).isEmpty());
        assertTrue(ItemStack.matches(diamond, valid.get(1)));

        var missing = new CompoundTag();
        missing.putString("id", "missing:removed_item");
        items.add(missing);
        var original = data.copy();
        assertNull(BodyPartBackpack.read(data, NbtOps.INSTANCE));
        assertEquals(original, data);
    }

    @Test
    void partialNewAppearanceDoesNotReplaceNamesWithTheOperatorsName() {
        var combined = merge(parts());
        var root = data(combined);
        root.getCompoundOrEmpty("body_part_appearances").remove("left_arm");
        var arm = new ItemStack(Items.STICK);
        assertFalse(BodyPartAppearance.restore(arm, combined, root, "left_arm",
                () -> fail("Only legacy items may use a fallback name"), NbtOps.INSTANCE));
    }

    @Test
    void existingPerPartNameAndSkinRecordsRemainReadable() {
        ItemStack combined = new ItemStack(Items.NETHERITE_SCRAP);
        CompoundTag root = data(combined);
        CompoundTag appearances = new CompoundTag();
        CompoundTag head = new CompoundTag();
        Component name = Component.translatable("item.minecraft.player_head")
                .withStyle(ChatFormatting.GOLD).append(Component.literal(" archive").withStyle(ChatFormatting.ITALIC));
        head.put("name", ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, name).getOrThrow());
        head.putString("local_skin", "archive/old-skin");
        head.putString("arm_model", "wide");
        appearances.put("head", head);
        root.put("body_part_appearances", appearances);
        ItemStack restored = new ItemStack(Items.PLAYER_HEAD);
        Component defaultName = restored.get(DataComponents.ITEM_NAME);

        assertTrue(BodyPartAppearance.restore(restored, combined, root, "head",
                () -> fail("A saved name must not use the legacy fallback"), NbtOps.INSTANCE));
        assertEquals(defaultName, restored.get(DataComponents.ITEM_NAME));
        assertEquals(name, restored.get(DataComponents.CUSTOM_NAME));
        assertEquals("archive/old-skin", data(restored).getStringOr("local_skin", ""));
        assertEquals("wide", data(restored).getStringOr("arm_model", ""));
    }

    @Test
    void malformedLocalSkinsAreRejectedInNewAndLegacyData() {
        for (Tag localSkin : List.of(StringTag.valueOf("pack/Uppercase skin"), IntTag.valueOf(7))) {
            ItemStack combined = merge(parts());
            CompoundTag root = data(combined);
            root.getCompoundOrEmpty("body_part_appearances").getCompoundOrEmpty("torso").put("local_skin", localSkin);
            ItemStack torso = new ItemStack(Items.LEATHER_CHESTPLATE);

            assertFalse(BodyPartAppearance.restore(torso, combined, root, "torso",
                    () -> fail("Invalid saved appearance must not fall back"), NbtOps.INSTANCE));
            assertFalse(data(torso).contains("local_skin"));

            CompoundTag legacy = new CompoundTag();
            legacy.put("local_skin", localSkin);
            assertFalse(BodyPartAppearance.restore(torso, combined, legacy, "torso",
                    () -> fail("Invalid legacy appearance must be rejected before naming"), NbtOps.INSTANCE));
            assertFalse(data(torso).contains("local_skin"));

            torso.set(DataComponents.CUSTOM_DATA, CustomData.of(legacy));
            CompoundTag captured = new CompoundTag();
            assertFalse(BodyPartAppearance.capture(captured, "torso", torso, NbtOps.INSTANCE));
            assertFalse(captured.contains("torso"));
        }
    }

    @Test
    void malformedItemNameDoesNotPartiallyRestoreAppearance() {
        List<ItemStack> originals = parts();
        originals.get(0).set(DataComponents.CUSTOM_NAME, Component.literal("Saved head"));
        ItemStack combined = merge(originals);
        CompoundTag root = data(combined);
        root.getCompoundOrEmpty("body_part_appearances").getCompoundOrEmpty("head").putInt("item_name", 7);
        ItemStack restored = new ItemStack(Items.PLAYER_HEAD);

        assertFalse(BodyPartAppearance.restore(restored, combined, root, "head",
                () -> fail("Invalid saved appearance must not fall back"), NbtOps.INSTANCE));
        assertNull(restored.get(DataComponents.CUSTOM_NAME));
    }

    @Test
    void legacyCombinedProfileAndExplicitArmModelStillSplitWithoutSavedNames() {
        ItemStack legacy = new ItemStack(Items.NETHERITE_SCRAP);
        ResolvableProfile profile = profile("Legacy", 3);
        legacy.set(DataComponents.PROFILE, profile);
        setSkin(legacy, null, "slim");
        ItemStack restored = new ItemStack(Items.STICK);
        Component legacyName = Component.literal("Legacy fallback");

        assertTrue(BodyPartAppearance.restore(restored, legacy, data(legacy), "left_arm", () -> legacyName, NbtOps.INSTANCE));
        assertEquals(legacyName, restored.get(DataComponents.CUSTOM_NAME));
        assertEquals(profile, restored.get(DataComponents.PROFILE));
        assertEquals("slim", data(restored).getStringOr("arm_model", ""));
    }

    private static List<ItemStack> parts() {
        return List.of(new ItemStack(Items.PLAYER_HEAD), new ItemStack(Items.LEATHER_CHESTPLATE),
                new ItemStack(Items.STICK), new ItemStack(Items.BLAZE_ROD),
                new ItemStack(Items.RABBIT_FOOT), new ItemStack(Items.LEATHER_BOOTS));
    }

    private static ItemStack merge(List<ItemStack> originals) {
        CompoundTag parts = new CompoundTag();
        for (int i = 0; i < originals.size(); i++) {
            assertTrue(BodyPartAppearance.capture(parts, PARTS.get(i), originals.get(i), NbtOps.INSTANCE));
        }
        ItemStack combined = new ItemStack(Items.NETHERITE_SCRAP);
        setSkin(combined, "ema", null);
        BodyPartAppearance.combine(combined, originals.get(1), parts);
        return combined;
    }

    private static ItemStack reload(ItemStack stack) {
        return ItemStack.CODEC.parse(NbtOps.INSTANCE, ItemStack.CODEC.encodeStart(NbtOps.INSTANCE, stack).getOrThrow()).getOrThrow();
    }

    private static void assertOriginalAppearances(List<ItemStack> originals, ItemStack combined) {
        CompoundTag combinedData = data(combined);
        for (int i = 0; i < originals.size(); i++) {
            ItemStack original = originals.get(i);
            ItemStack restored = new ItemStack(original.getItem());
            String part = PARTS.get(i);
            assertTrue(BodyPartAppearance.restore(restored, combined, combinedData, part,
                    () -> fail("Saved part must not use the operator's name: " + part), NbtOps.INSTANCE));
            assertEquals(original.get(DataComponents.CUSTOM_NAME), restored.get(DataComponents.CUSTOM_NAME), part);
            assertEquals(original.get(DataComponents.ITEM_NAME), restored.get(DataComponents.ITEM_NAME), part);
            ResolvableProfile expected = original.get(DataComponents.PROFILE);
            ResolvableProfile actual = restored.get(DataComponents.PROFILE);
            if (expected == null) {
                assertNull(actual, part);
            } else {
                assertNotNull(actual, part);
                assertEquals(expected.gameProfile().getId(), actual.gameProfile().getId(), part);
                assertEquals(expected.gameProfile().getName(), actual.gameProfile().getName(), part);
                assertEquals(expected.gameProfile().getProperties().get("textures"), actual.gameProfile().getProperties().get("textures"), part);
            }
            assertEquals(data(original).get("local_skin"), data(restored).get("local_skin"), part);
            assertEquals(data(original).get("arm_model"), data(restored).get("arm_model"), part);
        }
    }

    private static ResolvableProfile profile(String name, int id) {
        GameProfile gameProfile = new GameProfile(new UUID(0, id), name);
        gameProfile.getProperties().put("textures", new Property("textures", "c2tpbg=="));
        return new ResolvableProfile(gameProfile);
    }

    private static void setSkin(ItemStack stack, String localSkin, String armModel) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, data -> {
            if (localSkin != null) {
                data.putString("local_skin", localSkin);
            }
            if (armModel != null) {
                data.putString("arm_model", armModel);
            }
        });
    }

    private static CompoundTag data(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }
}
