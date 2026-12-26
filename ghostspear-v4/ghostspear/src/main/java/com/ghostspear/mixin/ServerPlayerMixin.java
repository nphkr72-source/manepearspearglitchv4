package com.ghostspear.mixin;

import com.ghostspear.GhostSpear;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {

    /**
     * A player in ghost mode is never sent to other players, so nothing about them is visible:
     * no body, no armor, no held item, no particles. Only the frozen clone is seen.
     */
    @Inject(method = "broadcastToPlayer", at = @At("HEAD"), cancellable = true)
    private void ghostspear$hide(ServerPlayer other, CallbackInfoReturnable<Boolean> cir) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (other != self && GhostSpear.isGhost(self.getUUID())) {
            cir.setReturnValue(false);
        }
    }
}
