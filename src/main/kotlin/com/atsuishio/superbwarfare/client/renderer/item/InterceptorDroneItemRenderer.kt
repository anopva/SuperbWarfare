package com.atsuishio.superbwarfare.client.renderer.item

import com.atsuishio.superbwarfare.client.model.item.InterceptorDroneItemModel
import com.atsuishio.superbwarfare.item.misc.InterceptorDroneItem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoItemRenderer

/** Рендер предмета «дрон-перехватчик»: GeckoLib-модель без рук (кубики-заглушки Righthand / Lefthand скрыты) */
class InterceptorDroneItemRenderer : GeoItemRenderer<InterceptorDroneItem>(InterceptorDroneItemModel()) {
    private var icon = false

    override fun renderByItem(stack: ItemStack, transformType: ItemDisplayContext, poseStack: PoseStack,
                              bufferIn: MultiBufferSource, packedLight: Int, packedOverlay: Int) {
        val previous = icon
        icon = transformType == ItemDisplayContext.GUI
        try {
            super.renderByItem(stack, transformType, poseStack, bufferIn, packedLight, packedOverlay)
        } finally {
            icon = previous
        }
    }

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
        // Модель interceptor.geo.json общая с пусковой (GeckoLib кэширует одну BakedGeoModel), а флаг hidden у кости хранится в ней.
        // Пустая пусковая прячет кость drone (InterceptorItemRenderer), и без сброса здесь дроны-предметы в слотах становились невидимыми.
        if (bone.name == "launcher" || bone.name.startsWith("blur_") || bone.name == "status_led") return
        if (bone.name == "Lefthand" || bone.name == "Righthand") bone.setHidden(true) else bone.setHidden(false)
        if (icon) {
            if (bone.name == "Lefthand" || bone.name == "Righthand") return
            withInterceptorIconPose(bone) {
                super.renderRecursively(stack, animatable, bone, type, buffer, bufferIn, isReRender,
                    partialTick, packedLightIn, packedOverlayIn, red, green, blue, alpha)
            }
            return
        }
        super.renderRecursively(
            stack, animatable, bone, type, buffer, bufferIn, isReRender, partialTick,
            packedLightIn, packedOverlayIn, red, green, blue, alpha
        )
    }
}
