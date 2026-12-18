package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.world.phys.Vec3
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource

/** Рендер дрона-перехватчика: направление модели интерполируется между тиками по partialTick */
class InterceptorDroneRenderer(manager: EntityRendererProvider.Context) :
    BasicProjectileRenderer<InterceptorDroneEntity>(manager) {

    // The base projectile renderer always returns true. Only cull this model,
    // allowing room for the propellers and one interpolated tick of travel.
    override fun shouldRender(
        pLivingEntity: InterceptorDroneEntity,
        pCamera: net.minecraft.client.renderer.culling.Frustum,
        pCamX: Double, pCamY: Double, pCamZ: Double
    ): Boolean = pCamera.isVisible(pLivingEntity.boundingBox.inflate(
        1.0 + pLivingEntity.deltaMovement.length()
    ))

    override fun render(entity: InterceptorDroneEntity, yaw: Float, partialTick: Float,
                        poseStack: PoseStack, buffer: MultiBufferSource, packedLight: Int) {
        if (entity.syncedTick <= entity.getHiddenTicks()) return
        if (entity.syncedTick > 18 || !entity.isClimbing) {
            super.render(entity, yaw, partialTick, poseStack, buffer, packedLight)
            return
        }
        poseStack.pushPose()
        try {
            InterceptorDeparture.align(entity, partialTick, poseStack)
            super.render(entity, yaw, partialTick, poseStack, buffer, packedLight)
        } finally {
            poseStack.popPose()
        }
    }

    override fun getRenderBank(entity: InterceptorDroneEntity, partialTick: Float) =
        entity.renderBank(partialTick)

    override fun getRenderDirection(entity: InterceptorDroneEntity, partialTick: Float): Vec3 =
        entity.getRenderDirection(partialTick)
}
