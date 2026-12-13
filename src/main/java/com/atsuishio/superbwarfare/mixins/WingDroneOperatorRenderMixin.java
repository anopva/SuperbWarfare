package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.WingDroneCameraClient;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps the operator's real player entity renderable while the camera is located on a remote Wing Drone.
 * Does not move the player or modify FPV Drone rendering/logic.
 *
 * Также снимает ограничение дальности прорисовки для мобов и игроков, пока камера на аппарате: иначе далёкие существа,
 * которые сервер присылает оператору (WingDroneChunkStreamer.isInDroneView), были бы в мире, но не рисовались.
 * Обрезка по экрану (frustum) остаётся как у ванили.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class WingDroneOperatorRenderMixin {
    /** Предел прорисовки существ с камеры аппарата, блоков: чуть больше радиуса, в котором сервер их присылает. */
    private static final double SUPERBWARFARE$FAR_RANGE_SQR = 192.0 * 192.0;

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
            return;
        }
        if (!(entity instanceof LivingEntity) || !WingDroneCameraClient.farEntitiesVisible()) return;
        // Ближние существа ваниль обрабатывает сама; здесь только те, что она отбросила бы по расстоянию
        if (entity.shouldRender(camX, camY, camZ)) return;
        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        if (dx * dx + dy * dy + dz * dz > SUPERBWARFARE$FAR_RANGE_SQR) return;
        if (entity.noCulling) {
            cir.setReturnValue(true);
            return;
        }
        AABB box = entity.getBoundingBoxForCulling().inflate(0.5);
        if (box.hasNaN() || box.getSize() == 0.0) {
            box = new AABB(entity.getX() - 2.0, entity.getY() - 2.0, entity.getZ() - 2.0,
                    entity.getX() + 2.0, entity.getY() + 2.0, entity.getZ() + 2.0);
        }
        cir.setReturnValue(frustum.isVisible(box));
    }
}
