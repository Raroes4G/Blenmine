package blendermine.net;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import io.netty.handler.codec.DecoderException;
import java.io.IOException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Any message of the mod, both ways: the same ones as between Minecraft and Blender. */
public record ScenePayload(Message message) implements CustomPacketPayload {
    public static final int MAX_SIZE = 256 << 20;
    public static final Type<ScenePayload> TYPE = new Type<>(BlenderMine.id("scene"));
    public static final StreamCodec<FriendlyByteBuf, ScenePayload> CODEC = CustomPacketPayload.codec(ScenePayload::write, ScenePayload::read);

    private static ScenePayload read(FriendlyByteBuf buf) {
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        try {
            return new ScenePayload(Message.parse(body));
        } catch (IOException e) {
            throw new DecoderException(e);
        }
    }

    private void write(FriendlyByteBuf buf) {
        buf.writeBytes(message.body());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
