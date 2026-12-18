package com.atsuishio.superbwarfare.client.renderer.item

import com.atsuishio.superbwarfare.client.model.item.InterceptorDroneItemModel
import com.atsuishio.superbwarfare.item.misc.InterceptorDroneItem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.ResourceLocation
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoItemRenderer

/** Рендер предмета «дрон-перехватчик»: GeckoLib-модель без рук (кубики-заглушки Righthand / Lefthand скрыты) */
class InterceptorDroneItemRenderer : GeoItemRenderer<InterceptorDroneItem>(InterceptorDroneItemModel()) {
    override fun getRenderType(
        animatable: InterceptorDroneItem?,
        texture: ResourceLocation?,
        bufferSource: MultiBufferSource?,
        partialTick: Float
    ): RenderType = RenderType.entityTranslucent(getTextureLocation(animatable))

    override fun renderRecursively(
        stack: PoseStack,
        animatable: InterceptorDroneItem?,
        bone: GeoBone,
        type: RenderType,
        buffer: MultiBufferSource,
        bufferIn: VertexConsumer,
        isReRender: Boolean,
        partialTick: Float,
        packedLightIn: Int,
        packedOverlayIn: Int,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        if (bone.name == "Lefthand" || bone.name == "Righthand") bone.setHidden(true)
        super.renderRecursively(
            stack, animatable, bone, type, buffer, bufferIn, isReRender, partialTick,
            packedLightIn, packedOverlayIn, red, green, blue, alpha
        )
    }
}
