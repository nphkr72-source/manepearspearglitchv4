package com.ghostspear.mixin;

import com.ghostspear.GhostSpear;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {

    @Shadow
    public ServerPlayer player;

    /**
     * In ghost mode the server does not apply the player's movement, so the server-side player stays at the
     * frozen body while the real player walks around. Only handled on the server thread (the packet is
     * first seen on the network thread and then re-run on the server thread).
     */
    @Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
    private void ghostspear$freeze(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (this.player.level().getServer().isSameThread() && GhostSpear.interceptMove(this.player, packet)) {
            ci.cancel();
        }
    }
}
