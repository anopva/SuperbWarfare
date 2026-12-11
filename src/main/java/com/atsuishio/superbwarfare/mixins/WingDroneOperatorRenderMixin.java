package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.WingDroneCameraClient;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps the operator's real player entity renderable while the camera is located on a remote Wing Drone.
 * Does not move the player or modify FPV Drone rendering/logic.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class WingDroneOperatorRenderMixin {
    @Inject(
        method = "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void superbwarfare$renderWingDroneOperator(Entity entity, Frustum frustum,
                                                        double camX, double camY, double camZ,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (entity == Minecraft.getInstance().player && WingDroneCameraClient.shouldRenderLocalOperator()) {
            cir.setReturnValue(true);
        }
    }
}
