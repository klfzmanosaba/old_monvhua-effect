package com.kuilunfuzhe.monvhua.network.hot_backpack_save;

import com.kuilunfuzhe.monvhua.MonvhuaMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public final class HotBackpackPackets {
    public static final int MAX_JSON_LENGTH = 8 * 1024 * 1024;

    private HotBackpackPackets() {
    }

    public static void registerS2C() {
        StateS2C.register();
        OperationResultS2C.register();
    }

    public static void registerC2S() {
        RequestStateC2S.register();
        SaveSpecialPlayersC2S.register();
        SaveAllPlayersC2S.register();
        ApplySnapshotC2S.register();
        ApplySnapshotToSelfC2S.register();
        UndoApplyC2S.register();
        EditSlotC2S.register();
    }

    public record StateS2C(String json) implements CustomPacketPayload {
        public static final Type<StateS2C> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "hot_backpack_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, StateS2C> CODEC = StreamCodec.ofMember(StateS2C::write, StateS2C::new);
        private static boolean registered;

        private StateS2C(RegistryFriendlyByteBuf buf) {
            this(buf.readUtf(MAX_JSON_LENGTH));
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeUtf(json, MAX_JSON_LENGTH);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playS2C().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record RequestStateC2S() implements CustomPacketPayload {
        public static final Type<RequestStateC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "request_hot_backpack_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestStateC2S> CODEC = StreamCodec.unit(new RequestStateC2S());
        private static boolean registered;

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record SaveSpecialPlayersC2S() implements CustomPacketPayload {
        public static final Type<SaveSpecialPlayersC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "save_hot_backpack_special_players"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SaveSpecialPlayersC2S> CODEC = StreamCodec.unit(new SaveSpecialPlayersC2S());
        private static boolean registered;

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record SaveAllPlayersC2S() implements CustomPacketPayload {
        public static final Type<SaveAllPlayersC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "save_hot_backpack_all_players"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SaveAllPlayersC2S> CODEC = StreamCodec.unit(new SaveAllPlayersC2S());
        private static boolean registered;

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record Preview(UUID sourceUuid, long timestamp, UUID archiveId, long revision) {
        private Preview(RegistryFriendlyByteBuf buf) {
            this(buf.readUUID(), buf.readLong(), buf.readUUID(), buf.readLong());
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeUUID(sourceUuid);
            buf.writeLong(timestamp);
            buf.writeUUID(archiveId);
            buf.writeLong(revision);
        }
    }

    public record ApplySnapshotC2S(Preview preview, UUID targetUuid) implements CustomPacketPayload {
        public static final Type<ApplySnapshotC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "apply_hot_backpack_snapshot_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ApplySnapshotC2S> CODEC = StreamCodec.ofMember(ApplySnapshotC2S::write, ApplySnapshotC2S::new);
        private static boolean registered;

        private ApplySnapshotC2S(RegistryFriendlyByteBuf buf) {
            this(new Preview(buf), buf.readUUID());
        }

        private void write(RegistryFriendlyByteBuf buf) {
            preview.write(buf);
            buf.writeUUID(targetUuid);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record ApplySnapshotToSelfC2S(Preview preview) implements CustomPacketPayload {
        public static final Type<ApplySnapshotToSelfC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "apply_hot_backpack_snapshot_self_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ApplySnapshotToSelfC2S> CODEC = StreamCodec.ofMember(ApplySnapshotToSelfC2S::write, ApplySnapshotToSelfC2S::new);
        private static boolean registered;

        private ApplySnapshotToSelfC2S(RegistryFriendlyByteBuf buf) {
            this(new Preview(buf));
        }

        private void write(RegistryFriendlyByteBuf buf) {
            preview.write(buf);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    public record UndoApplyC2S(long id, UUID targetUuid, boolean slotUndo, UUID slotUndoToken) implements CustomPacketPayload {
        public static final Type<UndoApplyC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "undo_hot_backpack_apply_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, UndoApplyC2S> CODEC = StreamCodec.ofMember(UndoApplyC2S::write, UndoApplyC2S::new);
        private static boolean registered;

        private UndoApplyC2S(RegistryFriendlyByteBuf buf) {
            this(buf.readLong(), buf.readUUID(), buf.readBoolean(), readOptionalUuid(buf));
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeLong(id);
            buf.writeUUID(targetUuid);
            buf.writeBoolean(slotUndo);
            writeOptionalUuid(buf, slotUndoToken);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    // A null preview edits the sender's inventory.
    public record EditSlotC2S(long id, Preview preview, int slot, String expected, String replacement)
            implements CustomPacketPayload {
        public static final Type<EditSlotC2S> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "edit_hot_backpack_slot_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, EditSlotC2S> CODEC = StreamCodec.ofMember(EditSlotC2S::write, EditSlotC2S::new);
        private static boolean registered;

        private EditSlotC2S(RegistryFriendlyByteBuf buf) {
            this(buf.readLong(), buf.readBoolean() ? new Preview(buf) : null, buf.readVarInt(),
                    buf.readUtf(MAX_JSON_LENGTH), buf.readUtf(MAX_JSON_LENGTH));
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeLong(id);
            buf.writeBoolean(preview != null);
            if (preview != null) {
                preview.write(buf);
            }
            buf.writeVarInt(slot);
            buf.writeUtf(expected, MAX_JSON_LENGTH);
            buf.writeUtf(replacement, MAX_JSON_LENGTH);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    // The token identifies a committed live slot edit, or the same edit when its undo succeeds.
    public record OperationResultS2C(long id, boolean accepted, UUID slotUndoToken) implements CustomPacketPayload {
        public static final Type<OperationResultS2C> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MonvhuaMod.MOD_ID, "hot_backpack_operation_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OperationResultS2C> CODEC =
                StreamCodec.ofMember(OperationResultS2C::write, OperationResultS2C::new);
        private static boolean registered;

        private OperationResultS2C(RegistryFriendlyByteBuf buf) {
            this(buf.readLong(), buf.readBoolean(), readOptionalUuid(buf));
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeLong(id);
            buf.writeBoolean(accepted);
            writeOptionalUuid(buf, slotUndoToken);
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playS2C().register(ID, CODEC);
                registered = true;
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    private static UUID readOptionalUuid(RegistryFriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readUUID() : null;
    }

    private static void writeOptionalUuid(RegistryFriendlyByteBuf buf, UUID value) {
        buf.writeBoolean(value != null);
        if (value != null) {
            buf.writeUUID(value);
        }
    }
}
