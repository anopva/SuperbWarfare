package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.world.phys.Vec3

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

    override fun getRenderBank(entity: InterceptorDroneEntity, partialTick: Float) =
        entity.renderBank(partialTick)

    override fun getRenderDirection(entity: InterceptorDroneEntity, partialTick: Float): Vec3 =
        entity.getRenderDirection(partialTick)
}
