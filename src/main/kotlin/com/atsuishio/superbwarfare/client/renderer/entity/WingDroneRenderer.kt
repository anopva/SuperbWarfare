package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.WingDroneModel
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import software.bernie.geckolib.renderer.GeoEntityRenderer

/**
 * Wing Drone body rendering follows the original FPV Drone renderer:
 * apply body yaw, pitch and roll to the pose stack, then always render the
 * main aircraft model. The onboard-camera view must not hide the aircraft.
 */
class WingDroneRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneEntity>(context, WingDroneModel()) {

    override fun getRenderType(
        animatable: WingDroneEntity,
        texture: ResourceLocation?,
        bufferSource: MultiBufferSource?,
        partialTick: Float
    ): RenderType = RenderType.entityTranslucent(getTextureLocation(animatable))

    override fun render(
        entity: WingDroneEntity,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        poseStack.pushPose()
        // Increase the complete aircraft model from 5.0 to 6.0 (1.2x).
        // Apply scale before body rotations so the model grows uniformly around its origin.
        poseStack.scale(MODEL_SCALE, MODEL_SCALE, MODEL_SCALE)
        // Same transform order and signs as DroneRenderer in Superb Warfare 0.8.9.2.
        poseStack.mulPose(Axis.YP.rotationDegrees(-Mth.rotLerp(partialTicks, entity.yRotO, entity.yRot)))
        poseStack.mulPose(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, entity.xRotO, entity.xRot)))
        poseStack.mulPose(Axis.ZP.rotationDegrees(entity.getBank(partialTicks)))
        super.render(entity, entityYaw, partialTicks, poseStack, buffer, packedLight)
        poseStack.popPose()
    }

    init {
        shadowRadius = 0.66f
    }

    companion object {
        private const val MODEL_SCALE = 1.2f
    }
}
