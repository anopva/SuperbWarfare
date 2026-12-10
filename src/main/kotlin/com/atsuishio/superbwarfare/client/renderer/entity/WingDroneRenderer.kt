package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.WingDroneModel
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider
import software.bernie.geckolib.renderer.GeoEntityRenderer

class WingDroneRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneEntity>(context, WingDroneModel()) {
    /** Оператор смотрит из аппарата от первого лица: собственная модель не рисуется, иначе камера оказывается внутри корпуса. */
    override fun render(
        entity: WingDroneEntity,
        entityYaw: Float,
        partialTick: Float,
        poseStack: com.mojang.blaze3d.vertex.PoseStack,
        bufferSource: net.minecraft.client.renderer.MultiBufferSource,
        packedLight: Int
    ) {
        if (com.atsuishio.superbwarfare.client.WingDroneCameraClient.isOperatorView(entity)) return
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight)
    }

    init {
        shadowRadius = 0.55f
    }
}
