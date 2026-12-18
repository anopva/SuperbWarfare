package com.atsuishio.superbwarfare.client.renderer.item

import com.atsuishio.superbwarfare.client.animation.AnimationHelper
import com.atsuishio.superbwarfare.client.animation.InterceptorArmScale
import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.client.model.item.InterceptorItemModel
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoItemRenderer

/** Рендер пусковой: GeckoLib-модель + руки игрока от первого лица (кости Righthand / Lefthand). */
class InterceptorItemRenderer : GeoItemRenderer<InterceptorItem>(InterceptorItemModel()) {
    private var transformType: ItemDisplayContext? = null
    private var currentStack: ItemStack = ItemStack.EMPTY

    override fun getRenderType(
        animatable: InterceptorItem?,
        texture: ResourceLocation?,
        bufferSource: MultiBufferSource?,
        partialTick: Float
    ): RenderType = RenderType.entityTranslucent(getTextureLocation(animatable))

    override fun renderByItem(
        stack: ItemStack,
        transformType: ItemDisplayContext,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int
    ) {
        this.transformType = transformType
        this.currentStack = stack
        super.renderByItem(stack, transformType, poseStack, bufferIn, packedLight, packedOverlay)
    }

    override fun renderRecursively(
        stack: PoseStack,
        animatable: InterceptorItem?,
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
        val name = bone.name
        val isArm = name == "Lefthand" || name == "Righthand"
        bone.setHidden(isArm) // «кубик-заглушка» руки не рисуем, вместо него рисуем руку игрока
        // Дрон после выстрела не сжимается, а просто пропадает из модели, когда уже вылетел из кадра
        // (дальше он летит настоящей сущностью). При перезарядке (reload) кость снова показывается.
        if (name == "drone") bone.setHidden(isDroneGone(currentStack))

        val player = localPlayer
        if (player != null && isArm && transformType?.firstPerson() == true) {
            // пусковая в первом лице уменьшена display-масштабом, руки возвращаем к нормальному размеру
            InterceptorArmScale.factor = armScaleCompensation(transformType)
            try {
                AnimationHelper.renderArms(player, this.renderPerspective, stack, name, bone, buffer, type, packedLightIn, false)
            } finally {
                InterceptorArmScale.factor = 1.0f
            }
        }
        super.renderRecursively(
            stack, animatable, bone, type, buffer, bufferIn, isReRender, partialTick,
            packedLightIn, packedOverlayIn, red, green, blue, alpha
        )
    }

    /** Обратный множитель к display-масштабу пусковой в первом лице (см. InterceptorItem.FIRST_PERSON_SCALE) */
    private fun armScaleCompensation(context: ItemDisplayContext?): Float {
        val scale = when (context) {
            ItemDisplayContext.FIRST_PERSON_LEFT_HAND -> InterceptorItem.FIRST_PERSON_SCALE * InterceptorItem.FIRST_PERSON_LEFT_FACTOR
            else -> InterceptorItem.FIRST_PERSON_SCALE
        }
        return 1.0f / scale
    }

    /** Дрон уже вылетел (анимация fire: 0.2 с) и пусковая не перезаряжается: кость drone не рисуем. */
    private fun isDroneGone(stack: ItemStack): Boolean {
        if (!InterceptorItem.isLaunched(stack) || InterceptorItem.isReloading(stack)) return false
        val sinceLaunch = InterceptorHandMotion.clientGameTime() - (stack.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L)
        return sinceLaunch >= InterceptorItem.DRONE_GONE_TICKS
    }
}
