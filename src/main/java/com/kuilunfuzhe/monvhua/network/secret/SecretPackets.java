package com.kuilunfuzhe.monvhua.network.secret;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public final class SecretPackets {
    private SecretPackets() {}

    public static void registerS2C() {
        ConfigS2C.register();
    }

    public static void registerC2S() {
        RequestConfigC2S.register();
        UpdateConfigC2S.register();
    }

    public record RequestConfigC2S(long requestId) implements CustomPacketPayload {
        public static final Type<RequestConfigC2S> ID =
                new Type<>(ResourceLocation.fromNamespaceAndPath("monvhua", "request_secret_config_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestConfigC2S> CODEC = StreamCodec.ofMember(
                (packet, buf) -> buf.writeVarLong(packet.requestId), buf -> new RequestConfigC2S(buf.readVarLong()));
        private static boolean registered = false;

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }
    }

    public enum Result {
        CURRENT,
        SAVED,
        CONFLICT,
        IO_ERROR,
        INVALID,
        DENIED,
        READ_ONLY
    }

    // Request IDs are positive. Zero identifies an unsolicited broadcast.
    public record ConfigS2C(long requestId, Result result, String json) implements CustomPacketPayload {
        public static final Type<ConfigS2C> ID =
                new Type<>(ResourceLocation.fromNamespaceAndPath("monvhua", "secret_config_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ConfigS2C> CODEC =
                StreamCodec.ofMember(ConfigS2C::write, ConfigS2C::new);
        private static boolean registered = false;

        private ConfigS2C(RegistryFriendlyByteBuf buf) {
            this(buf.readVarLong(), buf.readEnum(Result.class), buf.readUtf());
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeVarLong(requestId);
            buf.writeEnum(result);
            buf.writeUtf(json);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playS2C().register(ID, CODEC);
                registered = true;
            }
        }
    }

    public record UpdateConfigC2S(long requestId, String json) implements CustomPacketPayload {
        public static final Type<UpdateConfigC2S> ID =
                new Type<>(ResourceLocation.fromNamespaceAndPath("monvhua", "update_secret_config_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, UpdateConfigC2S> CODEC =
                StreamCodec.ofMember(UpdateConfigC2S::write, UpdateConfigC2S::new);
        private static boolean registered = false;

        private UpdateConfigC2S(RegistryFriendlyByteBuf buf) {
            this(buf.readVarLong(), buf.readUtf());
        }

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeVarLong(requestId);
            buf.writeUtf(json);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }

        public static void register() {
            if (!registered) {
                PayloadTypeRegistry.playC2S().register(ID, CODEC);
                registered = true;
            }
        }
    }
}