package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.world.phys.Vec3

/** Рендер дрона-перехватчика: направление модели интерполируется между тиками по partialTick */
class InterceptorDroneRenderer(manager: EntityRendererProvider.Context) :
    BasicProjectileRenderer<InterceptorDroneEntity>(manager) {

    override fun getRenderDirection(entity: InterceptorDroneEntity, partialTick: Float): Vec3 =
        entity.getRenderDirection(partialTick)
}
