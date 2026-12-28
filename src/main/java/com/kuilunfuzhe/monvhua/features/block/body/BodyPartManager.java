package com.kuilunfuzhe.monvhua.features.block.body;

import com.kuilunfuzhe.monvhua.command.GiveBodyPartCommand;
import com.kuilunfuzhe.monvhua.features.forensics.Forensics;
import com.kuilunfuzhe.monvhua.features.forensics.CorpseCarryService;
import com.kuilunfuzhe.monvhua.features.forensics.ForensicConfig;
import com.kuilunfuzhe.monvhua.features.block.body_skeletal.SkeletalBodyPart;
import com.kuilunfuzhe.monvhua.features.block.body_skeletal.SkeletalBodyPartBlockEntity;
import com.kuilunfuzhe.monvhua.features.hold_hands.HoldHandsManager;
import com.kuilunfuzhe.monvhua.item.modblock.moditems.Assembly_ModItems;
import com.kuilunfuzhe.monvhua.features.bodypose.network.PlacePoseEditorItemsC2SPacket;
import com.kuilunfuzhe.monvhua.features.bodypose.network.PlacePosedBodyC2SPacket;
import com.kuilunfuzhe.monvhua.features.bodypose.network.PlaceTrueSkeletalBodyC2SPacket;
import com.kuilunfuzhe.monvhua.network.hold_hands.HoldHandsInteractC2SPacket;
import com.kuilunfuzhe.monvhua.network.hold_hands.HoldHandsInputC2SPacket;
import com.kuilunfuzhe.monvhua.screen.BodyPartScreenHandler;
import com.kuilunfuzhe.monvhua.util.ImplementedInventory;
import com.mojang.math.Transformation;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class BodyPartManager {
	private static final List<String> PART_TYPES = List.of("head", "torso", "left_arm", "right_arm", "left_leg", "right_leg");

	// 死亡掉落肢体时每个肢体的四元数旋转
	private static final Quaternionf[] PART_ROTATIONS = {
		new Quaternionf(0.6087613f, 0.0f, 0.0f, 0.79335344f),
		new Quaternionf(0.6f, 0.0f, 0.0f, 0.79f),
		new Quaternionf(0.6733123f, 0.15081385f, -0.14311697f, 0.70952326f),
		new Quaternionf(0.7021285f, -0.12193926f, 0.12365657f, 0.69054717f),
		new Quaternionf(0.68573505f, 0.06322056f, -0.05999406f, 0.7226142f),
		new Quaternionf(0.69693834f, -0.07450287f, 0.07333822f, 0.70947003f)
	};

	private static void setLeftRotation(ItemDisplay display, Quaternionf rotation) {
		display.setTransformation(new Transformation(
				new Vector3f(),
				new Quaternionf(rotation),
				new Vector3f(1.0f, 1.0f, 1.0f),
				new Quaternionf()
		));
	}

	// Server-thread inventories belong to the live display, never to a saved UUID.
	public static final Map<ItemDisplay, NonNullList<ItemStack>> BODY_PART_DISPLAY_INVENTORIES = new IdentityHashMap<>();
	public static final Set<Item> BODY_PART_DISPLAY_ITEMS = Set.of(
		Assembly_ModItems.HEAD_ITEM, Assembly_ModItems.TORSO_ITEM,
		Assembly_ModItems.LEFT_ARM_ITEM, Assembly_ModItems.RIGHT_ARM_ITEM,
		Assembly_ModItems.LEFT_LEG_ITEM, Assembly_ModItems.RIGHT_LEG_ITEM
	);
	public static final Map<UUID, UUID> INTERACTION_TO_DISPLAY = new ConcurrentHashMap<>();
	public static final Map<UUID, UUID> DISPLAY_TO_INTERACTION = new ConcurrentHashMap<>();

	/** Shared by real death and terminal disconnect/spectator fallbacks; Forensics.beginDeath owns deduplication. */
	public static void spawnDeath(ServerPlayer player, net.minecraft.world.damagesource.DamageSource source) {
		if (!player.getTags().contains("dead_body") && !player.getTags().contains("dead_part")) return;
		if (com.kuilunfuzhe.monvhua.features.forensics.ForensicConfig.current.enabled && !Forensics.beginDeath(player, source)) return;
		ServerLevel world = (ServerLevel) player.level();
		BlockPos deathPos = player.blockPosition();
		ResolvableProfile profile = new ResolvableProfile(player.getGameProfile());
		String playerName = player.getName().getString();

		String detectedLocalSkin = null;
		for (String tag : player.getTags()) {
			if (tag.equals("dead_body") || tag.equals("dead_part")) continue;
			for (String skin : GiveBodyPartCommand.LOCAL_SKINS) {
				if (skin.equals(tag)) {
					detectedLocalSkin = skin;
					break;
				}
			}
			if (detectedLocalSkin != null) break;
		}

		if (player.getTags().contains("dead_part")) {
			Item[] partItems = new Item[]{
				Assembly_ModItems.HEAD_ITEM, Assembly_ModItems.TORSO_ITEM,
				Assembly_ModItems.LEFT_ARM_ITEM, Assembly_ModItems.RIGHT_ARM_ITEM,
				Assembly_ModItems.LEFT_LEG_ITEM, Assembly_ModItems.RIGHT_LEG_ITEM
			};
			String[] chineseNames = new String[]{"头部", "躯干", "左臂", "右臂", "左腿", "右腿"};
			double[] offsetsX = new double[]{0.0, 0, -0.6, 0.23, -0.3, 0.3};
			double[] offsetsY = new double[]{0.2, 0, -0.24, -0.24, -0.2, -0.2};
			double[] offsetsZ = new double[]{0.7, 0, -0.05, -0.1, -1.1, -1.1};

			for (int i = 0; i < 6; i++) {
				ItemStack stack = new ItemStack(partItems[i]);
				if (detectedLocalSkin != null) {
					CompoundTag nbt = new CompoundTag();
					nbt.putString("local_skin", detectedLocalSkin);
					nbt.putString("arm_model", "slim");
					stack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
				} else {
					stack.set(DataComponents.PROFILE, profile);
				}
				Component displayName = Component.literal("§6§k13§4" + playerName + "§r§6§k13§r" + "的" + chineseNames[i]);
				stack.set(DataComponents.CUSTOM_NAME, displayName);

				ItemDisplay display = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
				if (display != null) {
					display.setItemStack(stack);
					if (i == 0) {
						float headYaw = player.getYRot();
						float headPitch = player.getXRot();
						Quaternionf headRot = new Quaternionf().rotateY((float) Math.toRadians(-headYaw)).rotateX((float) Math.toRadians(headPitch));
						setLeftRotation(display, headRot);
					} else {
						setLeftRotation(display, PART_ROTATIONS[i]);
					}
					display.setPos(
						deathPos.getX() + 0.5 + offsetsX[i],
						deathPos.getY() + 0.3 + offsetsY[i],
						deathPos.getZ() + 0.5 + offsetsZ[i]
					);
					world.addFreshEntity(display);
					Forensics.attachDeath(player, display, new String[]{"head", "torso", "left_arm", "right_arm", "left_leg", "right_leg"}[i]);

					Interaction interaction = new Interaction(EntityType.INTERACTION, world);
					interaction.setPos(display.position());
					interaction.setWidth(0.75f);
					interaction.setHeight(0.75f);
					world.addFreshEntity(interaction);
					INTERACTION_TO_DISPLAY.put(interaction.getUUID(), display.getUUID());
					DISPLAY_TO_INTERACTION.put(display.getUUID(), interaction.getUUID());
					Forensics.link(display, interaction);
					if (i == 1) {
						NonNullList<ItemStack> hotbarInv = NonNullList.withSize(9, ItemStack.EMPTY);
						for (int j = 0; j < 9; j++) {
							hotbarInv.set(j, player.getInventory().getItem(j));
						}
						BODY_PART_DISPLAY_INVENTORIES.put(display, hotbarInv);
						Forensics.persistInventory(display);
					}
				}
			}
		} else if (player.getTags().contains("dead_body")) {
			Vec3 pos = new Vec3(deathPos.getX() + 0.5, deathPos.getY() + 0.3, deathPos.getZ() + 0.5);
			NonNullList<ItemStack> hotbarInv = NonNullList.withSize(9, ItemStack.EMPTY);
			for (int j = 0; j < 9; j++) {
				hotbarInv.set(j, player.getInventory().getItem(j));
			}
			if (detectedLocalSkin != null) {
				Forensics.attachDeath(player, createCombinedDisplayWithResult(world, pos, detectedLocalSkin, hotbarInv, null), "all");
			} else {
				Forensics.attachDeath(player, createCombinedDisplayWithResult(world, pos, playerName, hotbarInv, profile), "all");
			}
		}
	}

	public static void registerEvents() {
		// 玩家死亡掉落肢体/合并身体作为可交互展示实体
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player) spawnDeath(player, source);
		});

		// 右键交互实体：拾取或打开背包
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClientSide) return InteractionResult.PASS;
			if (!(entity instanceof Interaction interaction)) return InteractionResult.PASS;
			UUID displayUuid = INTERACTION_TO_DISPLAY.get(interaction.getUUID());
			if (displayUuid == null) return InteractionResult.PASS;
			Entity targetDisplay = world.getEntity(displayUuid);
            if(targetDisplay instanceof ItemDisplay pending && com.kuilunfuzhe.monvhua.features.forensics.physics.CorpsePhysicsCoordinator.pending(pending)) {
                player.displayClientMessage(Component.literal("姿态正在生成，请稍候"),true);return InteractionResult.FAIL;
            }
            if(player.isShiftKeyDown() && targetDisplay instanceof ItemDisplay posed
                    && com.kuilunfuzhe.monvhua.features.forensics.CorpsePoseRecord.present(posed.getItemStack())
                    && !(player.getMainHandItem().isEmpty()&&player.getOffhandItem().isEmpty())) {
                player.displayClientMessage(Component.literal("物理姿态尸体请通过空手轮盘搬运，暂不支持物品拾取"),true);return InteractionResult.FAIL;
            }
            if (targetDisplay instanceof ItemDisplay carried && CorpseCarryService.isCarried(carried)) return InteractionResult.SUCCESS;
            // The carry gesture opens the forensic wheel; do not also pick up the item.
            if (com.kuilunfuzhe.monvhua.features.forensics.ForensicConfig.current.enabled
                    && targetDisplay instanceof ItemDisplay body && Forensics.hasBinding(body.getItemStack())
                    && player.isShiftKeyDown() && player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty()) {
                return InteractionResult.SUCCESS;
            }

			// Keep legacy sneak pickup disabled: moving a corpse must use the wheel or carry request.

			// 物品在手时由画笔/橡皮等专用交互处理；尸体背包只接受双手空闲的普通右键。
			if (!player.getMainHandItem().isEmpty() || !player.getOffhandItem().isEmpty()) return InteractionResult.PASS;
			if (!(targetDisplay instanceof ItemDisplay body) || body.isRemoved()) {
				return InteractionResult.PASS;
			}
			NonNullList<ItemStack> inv = BODY_PART_DISPLAY_INVENTORIES.computeIfAbsent(body, display ->
					BodyPartBackpack.read(display.getItemStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag(),
							world.registryAccess().createSerializationContext(NbtOps.INSTANCE)));
			if (inv == null) {
				player.displayClientMessage(Component.literal("§c这个部位无法存放物品"), true);
				return InteractionResult.PASS;
			}
			Component displayName = body.getItemStack().getHoverName();
			player.openMenu(new MenuProvider() {
				@Override
				public Component getDisplayName() {
					return displayName;
				}
				@Override
				public AbstractContainerMenu createMenu(int syncId, Inventory playerInv, Player p) {
					return new BodyPartScreenHandler(syncId, playerInv, new ImplementedInventory() {
						@Override
						public NonNullList<ItemStack> getItems() {
							return inv;
						}
						@Override
						public void setChanged() {
							if (body.level() == world && BODY_PART_DISPLAY_INVENTORIES.get(body) == inv) {
								Forensics.persistInventory(body);
							}
						}

						@Override
						public void stopOpen(Player viewer) {
							setChanged();
						}

						@Override
						public boolean stillValid(Player viewer) {
							return viewer.level() == world && body.level() == world && !body.isRemoved()
									&& BODY_PART_DISPLAY_INVENTORIES.get(body) == inv;
						}
					});
				}
			});
			return InteractionResult.SUCCESS;
		});

		// 放置肢体物品作为展示实体（右键空气）
		UseItemCallback.EVENT.register((player, world, hand) -> {
			if (world.isClientSide) return InteractionResult.PASS;
			if (!(player instanceof ServerPlayer)) return InteractionResult.PASS;
			ItemStack stack = player.getMainHandItem();
			if (isCombinedBodyItem(stack)) {
				if (player.isShiftKeyDown()) return InteractionResult.PASS;
				BlockPos placePos = player.blockPosition();
				placeCombinedBody(world, placePos, stack, (ServerPlayer) player);
				return InteractionResult.SUCCESS;
			}
			if (!BODY_PART_DISPLAY_ITEMS.contains(stack.getItem())) return InteractionResult.PASS;
			if (!Forensics.valid((ServerLevel) world, stack, "item")) return InteractionResult.FAIL;
			if (player.isShiftKeyDown()) return InteractionResult.PASS;
			BlockPos placePos = player.blockPosition();
			ItemDisplay display = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
			if (display != null) {
				ItemStack placeStack = stack.copy();
				placeStack.setCount(1);
				if (!restorePlacedBackpack(display, placeStack, player)) {
					return InteractionResult.FAIL;
				}
				display.setItemStack(placeStack);
				display.setPos(placePos.getX() + 0.5, placePos.getY() + 0.3, placePos.getZ() + 0.5);
				if (!world.addFreshEntity(display)) {
					BODY_PART_DISPLAY_INVENTORIES.remove(display);
					return InteractionResult.FAIL;
				}
				Interaction interaction = new Interaction(EntityType.INTERACTION, world);
				interaction.setPos(display.position());
				interaction.setWidth(0.75f);
				interaction.setHeight(0.75f);
				if (!world.addFreshEntity(interaction)) { Forensics.discardPair((ServerLevel) world, display); return InteractionResult.FAIL; }
				Forensics.claim(display);
				INTERACTION_TO_DISPLAY.put(interaction.getUUID(), display.getUUID());
				DISPLAY_TO_INTERACTION.put(display.getUUID(), interaction.getUUID());
				Forensics.link(display, interaction);
				if (!player.isCreative() || Forensics.hasBinding(stack)) {
					stack.shrink(1);
					if (stack.isEmpty()) {
						player.getInventory().removeItem(stack);
					}
				}
			}
			return InteractionResult.SUCCESS;
		});

		// 放置肢体物品作为展示实体（右键方块）
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (world.isClientSide) return InteractionResult.PASS;
			if (!(player instanceof ServerPlayer)) return InteractionResult.PASS;
			ItemStack stack = player.getMainHandItem();
			if (isCombinedBodyItem(stack)) {
				BlockPos placePos = hitResult.getBlockPos().relative(hitResult.getDirection());
				placeCombinedBody(world, placePos, stack, (ServerPlayer) player);
				return InteractionResult.SUCCESS;
			}
			if (!BODY_PART_DISPLAY_ITEMS.contains(stack.getItem())) return InteractionResult.PASS;
			if (!Forensics.valid((ServerLevel) world, stack, "item")) return InteractionResult.FAIL;
			BlockPos placePos = hitResult.getBlockPos().relative(hitResult.getDirection());
			ItemDisplay display = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
			if (display != null) {
				ItemStack placeStack = stack.copy();
				placeStack.setCount(1);
				if (!restorePlacedBackpack(display, placeStack, player)) {
					return InteractionResult.FAIL;
				}
				display.setItemStack(placeStack);
				display.setPos(placePos.getX() + 0.5, placePos.getY(), placePos.getZ() + 0.5);
				if (!world.addFreshEntity(display)) {
					BODY_PART_DISPLAY_INVENTORIES.remove(display);
					return InteractionResult.FAIL;
				}
				Interaction interaction = new Interaction(EntityType.INTERACTION, world);
				interaction.setPos(display.position());
				interaction.setWidth(0.75f);
				interaction.setHeight(0.75f);
				if (!world.addFreshEntity(interaction)) { Forensics.discardPair((ServerLevel) world, display); return InteractionResult.FAIL; }
				Forensics.claim(display);
				INTERACTION_TO_DISPLAY.put(interaction.getUUID(), display.getUUID());
				DISPLAY_TO_INTERACTION.put(display.getUUID(), interaction.getUUID());
				Forensics.link(display, interaction);
				if (!player.isCreative() || Forensics.hasBinding(stack)) {
					stack.shrink(1);
					if (stack.isEmpty()) {
						player.getInventory().removeItem(stack);
					}
				}
			}
			return InteractionResult.SUCCESS;
		});

		ServerPlayNetworking.registerGlobalReceiver(HoldHandsInteractC2SPacket.ID, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> handleHoldHandsMiddleClick(player, payload.entityId()));
		});

		ServerPlayNetworking.registerGlobalReceiver(HoldHandsInputC2SPacket.ID, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> HoldHandsManager.onInputPacketReceived(player, payload));
		});

		ServerTickEvents.END_SERVER_TICK.register(HoldHandsManager::tick);
	}

	// ========== 核心方法 ==========

	public static String getPartType(ItemStack stack) {
		Item item = stack.getItem();
		if (item == Assembly_ModItems.HEAD_ITEM) return "head";
		if (item == Assembly_ModItems.TORSO_ITEM) return "torso";
		if (item == Assembly_ModItems.LEFT_ARM_ITEM) return "left_arm";
		if (item == Assembly_ModItems.RIGHT_ARM_ITEM) return "right_arm";
		if (item == Assembly_ModItems.LEFT_LEG_ITEM) return "left_leg";
		if (item == Assembly_ModItems.RIGHT_LEG_ITEM) return "right_leg";
		return null;
	}

	public static boolean isCombinedBodyItem(ItemStack stack) {
		ResourceLocation model = stack.get(DataComponents.ITEM_MODEL);
		return model != null && model.equals(ResourceLocation.fromNamespaceAndPath("monvhua", "combined_body"));
	}

	private static void handleHoldHandsMiddleClick(ServerPlayer player, int entityId) {
		if (player == null || (!player.isShiftKeyDown() && !player.getLastClientInput().shift()
				&& !HoldHandsManager.hasRecentSneakInput(player))) {
			return;
		}
		if (!(player.level() instanceof ServerLevel world)) {
			return;
		}
		Entity entity = world.getEntity(entityId);
		if (!(entity instanceof ServerPlayer target) || target == player) {
			return;
		}
		if (!target.isAlive() || player.distanceToSqr(target) > 36.0D) {
			return;
		}
		HoldHandsManager.togglePair(player, target);
	}

	public static void placeCombinedBody(Level world, BlockPos pos, ItemStack stack, ServerPlayer player) {
        if(com.kuilunfuzhe.monvhua.features.forensics.CorpsePoseRecord.present(stack)) {
            player.displayClientMessage(Component.literal("物理姿态物品暂不支持旧放置流程"),true);return;
        }
		if (!Forensics.valid((ServerLevel) world, stack, "item")) {
			return;
		}
		CompoundTag data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
		NonNullList<ItemStack> savedInv = BodyPartBackpack.read(data, world.registryAccess().createSerializationContext(NbtOps.INSTANCE));
		if (savedInv == null && data.contains(BodyPartBackpack.KEY)) {
			player.displayClientMessage(Component.literal("§c无法读取躯体背包，已取消放置"), true);
			return;
		}
		boolean bound = Forensics.hasBinding(stack);
		ItemStack visual = createLegacyCombinedStack("ema", null);
		if (!bound) {
			BodyPartAppearance.copyForPlacement(visual, stack, data);
			if (savedInv != null) {
				CustomData.update(DataComponents.CUSTOM_DATA, visual, root -> root.put(BodyPartBackpack.KEY, data.get(BodyPartBackpack.KEY)));
			}
		}

		ItemDisplay placed = spawnCombinedDisplay((ServerLevel) world, Vec3.atLowerCornerOf(pos).add(0.5, 0.2, 0.5),
				null, visual, true, true);
		if (placed == null) {
			return;
		}
		if (bound) {
			ItemStack carried = stack.copy();
			carried.setCount(1);
			placed.setItemStack(carried);
			Forensics.claim(placed);
			if (savedInv != null) {
				BODY_PART_DISPLAY_INVENTORIES.put(placed, savedInv);
			}
		}

		if (!player.isCreative() || bound) {
			stack.shrink(1);
			if (stack.isEmpty()) {
				player.getInventory().removeItem(stack);
			}
		}
	}

	public static int mergeBodyParts(ServerPlayer player) {
		ServerLevel world = (ServerLevel) player.level();
		Vec3 center = player.position();
		double radius = 5.0;

		Map<String, ItemDisplay> foundParts = new HashMap<>();

		AABB box = AABB.ofSize(center, radius, radius, radius);
		for (ItemDisplay display : world.getEntitiesOfClass(ItemDisplay.class, box, entity -> true)) {
			ItemStack stack = display.getItemStack();
			if (BODY_PART_DISPLAY_ITEMS.contains(stack.getItem())) {
				String partType = getPartType(stack);
				if (partType != null) {
					foundParts.put(partType, display);
				}
			}
		}

		if (!foundParts.keySet().containsAll(PART_TYPES)) {
			player.displayClientMessage(Component.literal("§c未集齐所有肢体，缺少: " +
				PART_TYPES.stream().filter(p -> !foundParts.containsKey(p)).collect(Collectors.joining(", "))), false);
			return 0;
		}

		String evidenceId = Forensics.binding(foundParts.get("torso").getItemStack()).getStringOr("id", "");
        for (ItemDisplay found : foundParts.values()) {
            if ((com.kuilunfuzhe.monvhua.features.forensics.CorpsePoseRecord.present(found.getItemStack()) || com.kuilunfuzhe.monvhua.features.forensics.physics.CorpsePhysicsCoordinator.pending(found))) {
                player.displayClientMessage(Component.literal("物理姿态尸体暂不支持合并"),true);return 0;
            }
            if (CorpseCarryService.isCarried(found)) return 0;
            if (!Forensics.binding(found.getItemStack()).getStringOr("id", "").equals(evidenceId)
                    || !Forensics.valid(world, found.getItemStack(), found.getUUID().toString())) {
                player.displayClientMessage(Component.literal("不能合并不同来源或失效的尸体部位"), true);
                return 0;
            }
        }
		ItemDisplay torsoDisplay = foundParts.get("torso");
		var ops = world.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		CompoundTag appearances = new CompoundTag();
		for (String part : PART_TYPES) {
			ItemDisplay display = foundParts.get(part);
			ItemStack stack = display.getItemStack();
			if (display != torsoDisplay && !BodyPartBackpack.canDiscard(
					stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY), BODY_PART_DISPLAY_INVENTORIES.get(display))) {
				player.displayClientMessage(Component.literal("§c非躯干部位的背包有物品或无法读取，已取消合并"), true);
				return 0;
			}
			if (!BodyPartAppearance.capture(appearances, part, stack, ops)) {
				player.displayClientMessage(Component.literal("§c无法保存肢体外观"), true);
				return 0;
			}
		}

		var torsoData = torsoDisplay.getItemStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
		var torsoInv = BodyPartBackpack.read(torsoData, ops);
		if (torsoInv == null && torsoData.contains(BodyPartBackpack.KEY)) {
			player.displayClientMessage(Component.literal("§c无法读取躯干背包，已取消合并"), true);
			return 0;
		}
		for (ItemDisplay display : foundParts.values()) {
			closeBackpack(display);
		}
		var liveTorsoInv = BODY_PART_DISPLAY_INVENTORIES.get(torsoDisplay);
		if (liveTorsoInv != null) {
			torsoInv = liveTorsoInv;
		} else if (torsoInv == null) {
			torsoInv = NonNullList.withSize(9, ItemStack.EMPTY);
		}
		ItemStack torsoStack = torsoDisplay.getItemStack();
		ItemStack visual = createLegacyCombinedStack("ema", null);
		BodyPartAppearance.combine(visual, torsoStack, appearances);
		if (!BodyPartBackpack.write(visual, torsoInv, ops)) {
			player.displayClientMessage(Component.literal("§c无法保存躯干背包"), true);
			return 0;
		}

		ItemDisplay merged = spawnCombinedDisplay(world, torsoDisplay.position(), null, visual, true, true);
		if (merged == null) {
			return 0;
		}
		for (ItemDisplay display : foundParts.values()) {
			if (!evidenceId.isEmpty()) {
				Forensics.retire(world, display.getItemStack());
			}
			Forensics.discardPair(world, display);
		}

		if (!evidenceId.isEmpty()) {
			CompoundTag binding = new CompoundTag();
			binding.putString("id", evidenceId);
			binding.putString("part", "all");
			ItemStack boundVisual = visual.copy();
			Forensics.copyWoundVisuals(torsoStack, boundVisual);
			Forensics.setBinding(boundVisual, binding);
			merged.setItemStack(boundVisual);
			Forensics.claim(merged);
		}
		player.displayClientMessage(Component.literal("§a成功合并肢体！"), false);
		return 1;
	}

	public static int splitCombinedBody(ServerPlayer player) {
		ServerLevel world = (ServerLevel) player.level();
		AABB box = new AABB(player.blockPosition()).inflate(3);
		int count = 0;

		for (ItemDisplay display : world.getEntitiesOfClass(ItemDisplay.class, box, e -> isCombinedBodyItem(e.getItemStack()))) {
			Vec3 pos = display.position();
			ItemStack combinedStack = display.getItemStack();
			if ((com.kuilunfuzhe.monvhua.features.forensics.CorpsePoseRecord.present(display.getItemStack()) || com.kuilunfuzhe.monvhua.features.forensics.physics.CorpsePhysicsCoordinator.pending(display))) {
                player.displayClientMessage(Component.literal("物理姿态尸体暂不支持拆分"),true);continue;
            }
            if (CorpseCarryService.isCarried(display)) continue;
			if (!Forensics.valid(world, combinedStack, display.getUUID().toString())) continue;
			CompoundTag evidence = Forensics.binding(combinedStack);
			boolean bound = !evidence.getStringOr("id", "").isEmpty();
			CompoundTag combinedData = combinedStack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
			var ops = world.registryAccess().createSerializationContext(NbtOps.INSTANCE);
			var torsoInv = BodyPartBackpack.readForSplit(combinedData, BODY_PART_DISPLAY_INVENTORIES.get(display), ops);
			if (torsoInv == null) {
				player.displayClientMessage(Component.literal("§c无法读取躯体背包，已取消拆分"), true);
				continue;
			}
			closeBackpack(display);

			List<ItemDisplay> stagedParts = new ArrayList<>();

			Item[] partItems = new Item[]{
				Assembly_ModItems.HEAD_ITEM, Assembly_ModItems.TORSO_ITEM,
				Assembly_ModItems.LEFT_ARM_ITEM, Assembly_ModItems.RIGHT_ARM_ITEM,
				Assembly_ModItems.LEFT_LEG_ITEM, Assembly_ModItems.RIGHT_LEG_ITEM
			};
			String[] chineseNames = new String[]{"头部", "躯干", "左臂", "右臂", "左腿", "右腿"};
			double[] offsetsX = new double[]{0.0, 0, -0.6, 0.23, -0.3, 0.3};
			double[] offsetsY = new double[]{0.2, 0, -0.24, -0.24, -0.2, -0.2};
			double[] offsetsZ = new double[]{0.7, 0, -0.05, -0.1, -1.1, -1.1};

			for (int i = 0; i < partItems.length; i++) {
				ItemStack stack = new ItemStack(partItems[i]);
				String part = PART_TYPES.get(i);
				String chineseName = chineseNames[i];
				if (!BodyPartAppearance.restore(stack, combinedStack, combinedData, part,
						() -> Component.literal("§6§k13§4" + player.getName().getString() + "§r§6§k13§r的" + chineseName), ops)) {
					player.displayClientMessage(Component.literal("§c无法读取原肢体外观"), true);
					break;
				}
				if ("torso".equals(part) && !BodyPartBackpack.write(stack, torsoInv, ops)) {
					player.displayClientMessage(Component.literal("§c无法保存躯干背包"), true);
					break;
				}

				ItemDisplay partDisplay = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
				if (partDisplay != null) {
					if (bound) {
						CompoundTag partBinding = evidence.copy();
						partBinding.putString("part", part);
						Forensics.setBinding(stack, partBinding);
						Forensics.copyWoundVisuals(combinedStack, stack);
					}
					partDisplay.setItemStack(stack);
					setLeftRotation(partDisplay, PART_ROTATIONS[i]);
					partDisplay.setPos(pos.x + offsetsX[i], pos.y + offsetsY[i], pos.z + offsetsZ[i]);
					if (!world.addFreshEntity(partDisplay)) {
						continue;
					}
					stagedParts.add(partDisplay);

					Interaction interaction = new Interaction(EntityType.INTERACTION, world);
					interaction.setPos(partDisplay.position());
					interaction.setWidth(0.75f);
					interaction.setHeight(0.75f);
					if (!world.addFreshEntity(interaction)) {
						stagedParts.remove(partDisplay);
						partDisplay.discard();
						continue;
					}
					INTERACTION_TO_DISPLAY.put(interaction.getUUID(), partDisplay.getUUID());
					DISPLAY_TO_INTERACTION.put(partDisplay.getUUID(), interaction.getUUID());
					Forensics.link(partDisplay, interaction);
				}
			}
			if (stagedParts.size() != partItems.length) {
				for (ItemDisplay staged : stagedParts) {
					Forensics.discardPair(world, staged);
				}
				continue;
			}
			if (bound) {
				Forensics.retire(world, combinedStack);
			}
			for (ItemDisplay staged : stagedParts) {
				Forensics.claim(staged);
			}
			Forensics.discardPair(world, display);

			count++;
		}
		return count;
	}

	public static void closeBackpack(ItemDisplay display) {
		var inventory = BODY_PART_DISPLAY_INVENTORIES.get(display);
		if (inventory == null || !(display.level() instanceof ServerLevel world)) {
			return;
		}
		for (ServerPlayer viewer : world.getServer().getPlayerList().getPlayers()) {
			if (viewer.containerMenu instanceof BodyPartScreenHandler screen && screen.views(inventory)) {
				viewer.closeContainer();
			}
		}
	}

	private static boolean restorePlacedBackpack(ItemDisplay display, ItemStack stack, Player player) {
		var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
		if (!data.contains(BodyPartBackpack.KEY)) {
			return true;
		}
		var saved = BodyPartBackpack.read(data.copyTag(), player.registryAccess().createSerializationContext(NbtOps.INSTANCE));
		if (saved == null) {
			player.displayClientMessage(Component.literal("§c无法读取肢体背包，已取消放置"), true);
			return false;
		}
		BODY_PART_DISPLAY_INVENTORIES.put(display, saved);
		return true;
	}

	public static int clearNearbyBackpackInteractions(ServerPlayer player, double radius) {
		ServerLevel world = (ServerLevel) player.level();
		AABB box = AABB.ofSize(player.position(), radius * 2.0D, radius * 2.0D, radius * 2.0D);
		int removed = 0;

		for (Interaction interaction : world.getEntitiesOfClass(Interaction.class, box, entity -> true)) {
			UUID interactionUuid = interaction.getUUID();
			UUID displayUuid = INTERACTION_TO_DISPLAY.get(interactionUuid);
			if (displayUuid == null) {
				continue;
			}
			Entity display = world.getEntity(displayUuid);
			if (display instanceof ItemDisplay body && Forensics.hasBinding(body.getItemStack())) {
				continue;
			}
			boolean hasBackpack = display instanceof ItemDisplay body && (BODY_PART_DISPLAY_INVENTORIES.containsKey(body)
					|| body.getItemStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(BodyPartBackpack.KEY));
			boolean missingDisplay = display == null;
			if (!hasBackpack && !missingDisplay) {
				continue;
			}

			if (display instanceof ItemDisplay body) {
				closeBackpack(body);
			}
			INTERACTION_TO_DISPLAY.remove(interactionUuid);
			DISPLAY_TO_INTERACTION.remove(displayUuid);
			interaction.remove(Entity.RemovalReason.DISCARDED);
			removed++;
		}

		return removed;
	}

	public static int applySkeletalPose(ServerPlayer player, float[] poseValues, int radius) {
		return applySkeletalPose(player, poseValues, null, radius);
	}

	public static int applySkeletalPose(ServerPlayer player, float[] poseValues, float[] bendValues, int radius) {
		if (poseValues == null || poseValues.length < PlacePosedBodyC2SPacket.ROTATION_VALUE_COUNT) {
			player.displayClientMessage(Component.literal("Invalid skeletal pose payload"), true);
			return 0;
		}

		ServerLevel world = (ServerLevel) player.level();
		BlockPos center = player.blockPosition();
		int stride = poseValues.length >= PlacePosedBodyC2SPacket.POSE_VALUE_COUNT
				? PlacePosedBodyC2SPacket.POSE_VALUE_STRIDE
				: 3;
		int updated = 0;

		for (int x = -radius; x <= radius; x++) {
			for (int y = -radius; y <= radius; y++) {
				for (int z = -radius; z <= radius; z++) {
					BlockPos pos = center.offset(x, y, z);
					if (!(world.getBlockEntity(pos) instanceof SkeletalBodyPartBlockEntity skeletal)) {
						continue;
					}
					int partIndex = getPoseIndex(skeletal.getPart());
					int offset = partIndex * stride;
					int bendOffset = partIndex * 3;
					float bendPitch = bendValues != null && bendValues.length >= bendOffset + 3 ? bendValues[bendOffset] : 0.0F;
					float bendYaw = bendValues != null && bendValues.length >= bendOffset + 3 ? bendValues[bendOffset + 1] : 0.0F;
					float bendRoll = bendValues != null && bendValues.length >= bendOffset + 3 ? bendValues[bendOffset + 2] : 0.0F;
					skeletal.setSkeletalPose(poseValues[offset], poseValues[offset + 1], poseValues[offset + 2],
							bendPitch, bendYaw, bendRoll);
					updated++;
				}
			}
		}

		player.displayClientMessage(Component.literal("Applied skeletal pose to " + updated + " body part block(s)"), true);
		return updated;
	}

	private static int getPoseIndex(SkeletalBodyPart part) {
		return switch (part) {
			case HEAD -> 0;
			case TORSO -> 1;
			case LEFT_ARM -> 2;
			case RIGHT_ARM -> 3;
			case LEFT_LEG -> 4;
			case RIGHT_LEG -> 5;
		};
	}

	public static void createCombinedDisplay(ServerLevel world, Vec3 pos, String skinName, NonNullList<ItemStack> torsoInv, ResolvableProfile profile) {
        createCombinedDisplayWithResult(world, pos, skinName, torsoInv, profile);
    }

	private static ItemDisplay createCombinedDisplayWithResult(ServerLevel world, Vec3 pos, String skinName, NonNullList<ItemStack> torsoInv, ResolvableProfile profile) {
		return spawnCombinedDisplay(world, pos, torsoInv, createLegacyCombinedStack(skinName, profile), true, true);
	}

	private static ItemStack createLegacyCombinedStack(String skinName, ResolvableProfile profile) {
		return createCombinedStack(skinName, profile, false, null, null, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, null);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, String skinName, boolean slim, float[] poseValues) {
		createPosedCombinedDisplay(player, skinName, slim, poseValues, null, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, String skinName, boolean slim, float[] poseValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll) {
		createPosedCombinedDisplay(player, skinName, slim, poseValues, null,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, 1.0F);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, String skinName, boolean slim, float[] poseValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplay(player, skinName, slim, poseValues, null,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, String skinName, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplay(player, skinName, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, true);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, String skinName, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		Vec3 pos = getDefaultPosePlacementBase(player);
		createPosedCombinedDisplayAt(player, pos, skinName, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
	}

	public static void createPosedCombinedDisplayAt(ServerPlayer player, Vec3 pos, String skinName, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplayAt(player, pos, skinName, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, true);
	}

	public static void createPosedCombinedDisplayAt(ServerPlayer player, Vec3 pos, String skinName, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		createCombinedDisplay(world, pos, skinName, backpackEnabled ? NonNullList.withSize(9, ItemStack.EMPTY) : null, null, slim, poseValues, bendValues, false,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
		player.displayClientMessage(Component.literal("Placed posed body model"), true);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim, float[] poseValues) {
		createPosedCombinedDisplay(player, profile, slim, poseValues, null, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim, float[] poseValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll) {
		createPosedCombinedDisplay(player, profile, slim, poseValues, null,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, 1.0F);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim, float[] poseValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplay(player, profile, slim, poseValues, null,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplay(player, profile, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, true);
	}

	public static void createPosedCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		Vec3 pos = getDefaultPosePlacementBase(player);
		createPosedCombinedDisplayAt(player, pos, profile, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
	}

	public static void createPosedCombinedDisplayAt(ServerPlayer player, Vec3 pos, ResolvableProfile profile, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		createPosedCombinedDisplayAt(player, pos, profile, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, true);
	}

	public static void createPosedCombinedDisplayAt(ServerPlayer player, Vec3 pos, ResolvableProfile profile, boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		createCombinedDisplay(world, pos, "", backpackEnabled ? NonNullList.withSize(9, ItemStack.EMPTY) : null, profile, slim, poseValues, bendValues, false,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
		player.displayClientMessage(Component.literal("Placed posed body model"), true);
	}

	public static void createTrueSkeletalCombinedDisplay(ServerPlayer player, String skinName, boolean slim,
			List<PlaceTrueSkeletalBodyC2SPacket.BonePose> bones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		createTrueSkeletalCombinedDisplayAt(player, getDefaultPosePlacementBase(player), skinName, slim, bones,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
	}

	public static void createTrueSkeletalCombinedDisplayAt(ServerPlayer player, Vec3 pos, String skinName, boolean slim,
			List<PlaceTrueSkeletalBodyC2SPacket.BonePose> bones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		createCombinedDisplay(world, pos, skinName, backpackEnabled ? NonNullList.withSize(9, ItemStack.EMPTY) : null, null, slim, null, null, false,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled, bones);
		player.displayClientMessage(Component.literal("Placed true skeletal body model"), true);
	}

	public static void createTrueSkeletalCombinedDisplay(ServerPlayer player, ResolvableProfile profile, boolean slim,
			List<PlaceTrueSkeletalBodyC2SPacket.BonePose> bones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		createTrueSkeletalCombinedDisplayAt(player, getDefaultPosePlacementBase(player), profile, slim, bones,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled);
	}

	public static void createTrueSkeletalCombinedDisplayAt(ServerPlayer player, Vec3 pos, ResolvableProfile profile, boolean slim,
			List<PlaceTrueSkeletalBodyC2SPacket.BonePose> bones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean backpackEnabled) {
		ServerLevel world = (ServerLevel) player.level();
		createCombinedDisplay(world, pos, "", backpackEnabled ? NonNullList.withSize(9, ItemStack.EMPTY) : null, profile, slim, null, null, false,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, backpackEnabled, bones);
		player.displayClientMessage(Component.literal("Placed true skeletal body model"), true);
	}

	public static void createPoseEditorItemDisplays(ServerPlayer player, List<PlacePoseEditorItemsC2SPacket.ItemPlacement> placements) {
		createPoseEditorItemDisplays(player, placements, getDefaultPosePlacementBase(player));
	}

	public static void createPoseEditorItemDisplays(ServerPlayer player, List<PlacePoseEditorItemsC2SPacket.ItemPlacement> placements, Vec3 basePos) {
		if (placements == null || placements.isEmpty()) {
			player.displayClientMessage(Component.literal("No pose editor item models to place"), true);
			return;
		}
		ServerLevel world = (ServerLevel) player.level();
		int placed = 0;
		for (PlacePoseEditorItemsC2SPacket.ItemPlacement placement : placements) {
			Item item = BuiltInRegistries.ITEM.getValue(placement.itemId());
			if (item == Items.AIR) {
				continue;
			}
			ItemDisplay display = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
			if (display == null) {
				continue;
			}
			display.setItemStack(new ItemStack(item));
			display.setItemTransform(placement.displayContext());
			display.setPos(basePos.x + placement.offsetX(), basePos.y + placement.offsetY(), basePos.z + placement.offsetZ());
			Quaternionf rotation = new Quaternionf()
					.rotateX((float) Math.toRadians(placement.pitch()))
					.rotateY((float) Math.toRadians(-placement.yaw()))
					.rotateZ((float) Math.toRadians(placement.roll()));
			setLeftRotation(display, rotation);
			world.addFreshEntity(display);
			placed++;
		}
		player.displayClientMessage(Component.literal("Placed " + placed + " pose editor item model(s)"), true);
	}

	private static ItemDisplay createCombinedDisplay(ServerLevel world, Vec3 pos, String skinName, NonNullList<ItemStack> torsoInv, ResolvableProfile profile,
			boolean slim, float[] poseValues, float[] bendValues, boolean lyingDown,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean interactionEnabled) {
		return createCombinedDisplay(world, pos, skinName, torsoInv, profile, slim, poseValues, bendValues, lyingDown,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, interactionEnabled, null);
	}

	private static ItemDisplay createCombinedDisplay(ServerLevel world, Vec3 pos, String skinName, NonNullList<ItemStack> torsoInv, ResolvableProfile profile,
			boolean slim, float[] poseValues, float[] bendValues, boolean lyingDown,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			boolean interactionEnabled, List<PlaceTrueSkeletalBodyC2SPacket.BonePose> trueSkeletalBones) {
		ItemStack stack = createCombinedStack(skinName, profile, slim, poseValues, bendValues,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale, trueSkeletalBones);
		return spawnCombinedDisplay(world, pos, torsoInv, stack, lyingDown, interactionEnabled);
	}

	private static ItemStack createCombinedStack(String skinName, ResolvableProfile profile,
			boolean slim, float[] poseValues, float[] bendValues,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale,
			List<PlaceTrueSkeletalBodyC2SPacket.BonePose> trueSkeletalBones) {
		ItemStack combinedStack = new ItemStack(Items.NETHERITE_SCRAP);
		combinedStack.set(DataComponents.ITEM_MODEL, ResourceLocation.fromNamespaceAndPath("monvhua", "combined_body"));
		if (profile != null) {
			combinedStack.set(DataComponents.PROFILE, profile);
			if (poseValues != null || bendValues != null || trueSkeletalBones != null || slim
					|| hasPlacementTransform(offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale)) {
				CompoundTag nbt = new CompoundTag();
				if (slim) {
					nbt.putString("arm_model", "slim");
				}
				writePoseValues(nbt, poseValues);
				writeBendValues(nbt, bendValues);
				writeTrueSkeletalPoseValues(nbt, trueSkeletalBones);
				writePlacementTransform(nbt, offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
				combinedStack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
			}
		} else {
			CompoundTag nbt = new CompoundTag();
			nbt.putString("local_skin", skinName);
			if (slim) {
				nbt.putString("arm_model", "slim");
			}
			writePoseValues(nbt, poseValues);
			writeBendValues(nbt, bendValues);
			writeTrueSkeletalPoseValues(nbt, trueSkeletalBones);
			writePlacementTransform(nbt, offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
			combinedStack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
		}
		combinedStack.set(DataComponents.CUSTOM_NAME, Component.literal("§6§k13§4躯体§r§6§k13§r"));
		combinedStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return combinedStack;
	}

	private static ItemDisplay spawnCombinedDisplay(ServerLevel world, Vec3 pos, NonNullList<ItemStack> torsoInv,
			ItemStack combinedStack, boolean lyingDown, boolean interactionEnabled) {
		ItemDisplay display = EntityType.ITEM_DISPLAY.create(world, EntitySpawnReason.TRIGGERED);
		if (display != null) {
			display.setItemStack(combinedStack);
			display.setPos(pos);
			if (lyingDown) {
				setLeftRotation(display, new Quaternionf().rotateX((float) Math.toRadians(90)));
			}
			if (!world.addFreshEntity(display)) {
				return null;
			}

			if (interactionEnabled) {
				Interaction interaction = new Interaction(EntityType.INTERACTION, world);
				interaction.setPos(pos.x, lyingDown ? pos.y - 0.3 : pos.y - 1.5, pos.z);
				interaction.setWidth(0.9f);
				interaction.setHeight(lyingDown ? 0.8f : 1.8f);
				if (!world.addFreshEntity(interaction)) {
					display.discard();
					return null;
				}
				INTERACTION_TO_DISPLAY.put(interaction.getUUID(), display.getUUID());
				DISPLAY_TO_INTERACTION.put(display.getUUID(), interaction.getUUID());
				Forensics.link(display, interaction);
				if (torsoInv != null) {
					BODY_PART_DISPLAY_INVENTORIES.put(display, torsoInv);
					Forensics.persistInventory(display);
				}
			}
		}
		return display;
	}

	private static Vec3 getHorizontalForward(ServerPlayer player) {
		double rad = Math.toRadians(player.getYRot());
		return new Vec3(-Math.sin(rad), 0, Math.cos(rad)).normalize();
	}

	private static Vec3 getDefaultPosePlacementBase(ServerPlayer player) {
		Vec3 forward = getHorizontalForward(player);
		return player.position().add(forward.x, 1.5D, forward.z);
	}

	public static boolean updatePlacedCombinedDisplayPose(ServerPlayer player, int entityId, String poseMode,
			float[] poseValues, float[] bendValues, List<PlaceTrueSkeletalBodyC2SPacket.BonePose> trueSkeletalBones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll,
			float modelScale, boolean liveUpdate) {
		if (!(player.level().getEntity(entityId) instanceof ItemDisplay display)) {
			player.displayClientMessage(Component.literal("Target body model was not found"), true);
			return false;
		}
        if((com.kuilunfuzhe.monvhua.features.forensics.CorpsePoseRecord.present(display.getItemStack()) || com.kuilunfuzhe.monvhua.features.forensics.physics.CorpsePhysicsCoordinator.pending(display))) {
            player.displayClientMessage(Component.literal("物理姿态尸体不可混用旧姿态编辑，请先由管理员清除物理姿态"),true);return false;
        }

		ItemStack stack = display.getItemStack().copy();
		if (!ResourceLocation.fromNamespaceAndPath("monvhua", "combined_body").equals(stack.get(DataComponents.ITEM_MODEL))) {
			player.displayClientMessage(Component.literal("Target is not a combined body model"), true);
			return false;
		}
		CustomData component = stack.get(DataComponents.CUSTOM_DATA);
		CompoundTag nbt = component != null ? component.copyTag() : new CompoundTag();
		writeCombinedBodyPoseData(nbt, poseMode, poseValues, bendValues, trueSkeletalBones,
				offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
		display.setItemStack(stack);
		if (!liveUpdate) {
			player.displayClientMessage(Component.literal("Updated placed body model pose"), true);
		}
		return true;
	}

	public static void writeCombinedBodyPoseData(CompoundTag nbt, String poseMode,
			float[] poseValues, float[] bendValues, List<PlaceTrueSkeletalBodyC2SPacket.BonePose> trueSkeletalBones,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll,
			float modelScale) {
		clearPoseData(nbt);
		if ("true_skeletal".equals(poseMode)) {
			writeTrueSkeletalPoseValues(nbt, trueSkeletalBones);
		} else {
			writePoseValues(nbt, poseValues);
			writeBendValues(nbt, bendValues);
		}
		writePlacementTransform(nbt, offsetX, offsetY, offsetZ, rotationPitch, rotationYaw, rotationRoll, modelScale);
	}

	private static void clearPoseData(CompoundTag nbt) {
		nbt.remove("body_pose_mode");
		nbt.remove("true_skeletal_bones");
		for (String part : new String[]{"head", "torso", "left_arm", "right_arm", "left_leg", "right_leg"}) {
			nbt.remove("pose_" + part + "_pitch");
			nbt.remove("pose_" + part + "_yaw");
			nbt.remove("pose_" + part + "_roll");
			nbt.remove("pose_" + part + "_scale");
			nbt.remove("bend_" + part + "_pitch");
			nbt.remove("bend_" + part + "_yaw");
			nbt.remove("bend_" + part + "_roll");
		}
	}

	public static void writePoseValues(CompoundTag nbt, float[] poseValues) {
		if (poseValues == null || poseValues.length < PlacePosedBodyC2SPacket.ROTATION_VALUE_COUNT) {
			return;
		}
		boolean hasScaleValues = poseValues.length >= PlacePosedBodyC2SPacket.POSE_VALUE_COUNT;
		int stride = hasScaleValues ? PlacePosedBodyC2SPacket.POSE_VALUE_STRIDE : 3;
		writePose(nbt, poseValues, 0 * stride, "head", hasScaleValues);
		writePose(nbt, poseValues, 1 * stride, "torso", hasScaleValues);
		writePose(nbt, poseValues, 2 * stride, "left_arm", hasScaleValues);
		writePose(nbt, poseValues, 3 * stride, "right_arm", hasScaleValues);
		writePose(nbt, poseValues, 4 * stride, "left_leg", hasScaleValues);
		writePose(nbt, poseValues, 5 * stride, "right_leg", hasScaleValues);
	}

	private static void writePose(CompoundTag nbt, float[] values, int offset, String part, boolean hasScaleValue) {
		nbt.putFloat("pose_" + part + "_pitch", values[offset]);
		nbt.putFloat("pose_" + part + "_yaw", values[offset + 1]);
		nbt.putFloat("pose_" + part + "_roll", values[offset + 2]);
		if (hasScaleValue) {
			nbt.putFloat("pose_" + part + "_scale", Math.max(0.1F, values[offset + 3]));
		}
	}

	public static void writeBendValues(CompoundTag nbt, float[] bendValues) {
		if (bendValues == null || bendValues.length < PlacePosedBodyC2SPacket.BEND_VALUE_COUNT) {
			return;
		}
		writeBend(nbt, bendValues, 0, "head");
		writeBend(nbt, bendValues, 3, "torso");
		writeBend(nbt, bendValues, 6, "left_arm");
		writeBend(nbt, bendValues, 9, "right_arm");
		writeBend(nbt, bendValues, 12, "left_leg");
		writeBend(nbt, bendValues, 15, "right_leg");
	}

	private static void writeBend(CompoundTag nbt, float[] values, int offset, String part) {
		nbt.putFloat("bend_" + part + "_pitch", values[offset]);
		nbt.putFloat("bend_" + part + "_yaw", values[offset + 1]);
		nbt.putFloat("bend_" + part + "_roll", values[offset + 2]);
	}

	public static void writeTrueSkeletalPoseValues(CompoundTag nbt, List<PlaceTrueSkeletalBodyC2SPacket.BonePose> bones) {
		if (bones == null) {
			return;
		}
		nbt.putString("body_pose_mode", "true_skeletal");
		ListTag list = new ListTag();
		for (PlaceTrueSkeletalBodyC2SPacket.BonePose pose : bones) {
			if (pose.name().isBlank()) {
				continue;
			}
			CompoundTag entry = new CompoundTag();
			entry.putString("name", pose.name());
			entry.putFloat("pitch", pose.pitch());
			entry.putFloat("yaw", pose.yaw());
			entry.putFloat("roll", pose.roll());
			entry.putFloat("offset_x", pose.offsetX());
			entry.putFloat("offset_y", pose.offsetY());
			entry.putFloat("offset_z", pose.offsetZ());
			entry.putFloat("scale", Math.max(0.1F, pose.scale()));
			entry.putBoolean("visible", pose.visible());
			list.add(entry);
		}
		nbt.put("true_skeletal_bones", list);
	}

	private static boolean hasPlacementTransform(float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll,
			float modelScale) {
		return offsetX != 0.0F || offsetY != 0.0F || offsetZ != 0.0F
				|| rotationPitch != 0.0F || rotationYaw != 0.0F || rotationRoll != 0.0F
				|| modelScale != 1.0F;
	}

	public static void writePlacementTransform(CompoundTag nbt,
			float offsetX, float offsetY, float offsetZ, float rotationPitch, float rotationYaw, float rotationRoll, float modelScale) {
		nbt.putFloat("pose_model_offset_x", offsetX);
		nbt.putFloat("pose_model_offset_y", offsetY);
		nbt.putFloat("pose_model_offset_z", offsetZ);
		nbt.putFloat("pose_model_pitch", rotationPitch);
		nbt.putFloat("pose_model_yaw", rotationYaw);
		nbt.putFloat("pose_model_roll", rotationRoll);
		nbt.putFloat("pose_model_scale", Math.max(0.1F, modelScale));
	}
}
