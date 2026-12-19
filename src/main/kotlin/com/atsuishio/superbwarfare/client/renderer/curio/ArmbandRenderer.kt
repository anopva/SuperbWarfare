package com.atsuishio.superbwarfare.client.renderer.curio

import com.atsuishio.superbwarfare.item.curio.ArmbandItem
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.model.EntityModel
import net.minecraft.client.model.HumanoidModel
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.blockentity.BannerRenderer
import net.minecraft.client.renderer.entity.RenderLayerParent
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.client.resources.model.ModelBakery
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BannerBlockEntity
import top.theillusivec4.curios.api.SlotContext
import top.theillusivec4.curios.api.client.ICurioRenderer

/**
 * Рисует повязку на внешней стороне правого плеча. Узор берётся из NBT так же,
 * как у флага (BlockEntityTag.Patterns). Поверх нагрудника повязка сдвигается наружу.
 */
class ArmbandRenderer : ICurioRenderer {
    private val flag: ModelPart by lazy { mc.entityModels.bakeLayer(ModelLayers.BANNER).getChild("flag") }

    override fun <T : LivingEntity?, M : EntityModel<T?>?> render(
        stack: ItemStack,
        slotContext: SlotContext,
        matrixStack: PoseStack,
        renderLayerParent: RenderLayerParent<T?, M?>?,
        renderTypeBuffer: MultiBufferSource,
        light: Int,
        limbSwing: Float,
        limbSwingAmount: Float,
        partialTicks: Float,
        ageInTicks: Float,
        netHeadYaw: Float,
        headPitch: Float
    ) {
        val item = stack.item as? ArmbandItem ?: return
        val model = renderLayerParent?.model as? HumanoidModel<*> ?: return
        val entity = slotContext.entity()

        val patterns = BannerBlockEntity.createPatterns(item.color, BannerBlockEntity.getItemPatterns(stack))

        // любой предмет в слоте нагрудника (ваниль, моды, накладки) считается бронёй
        val armored = !entity.getItemBySlot(EquipmentSlot.CHEST).isEmpty
        val slim = (entity as? AbstractClientPlayer)?.modelName == "slim"

        // Кольцо вокруг руки (пиксели модели): плоскость кольца по X (наружная и внутренняя) и половина глубины по Z.
        // Лицевая сторона ткани выступает за плоскость кольца на T, то есть наружу всего на ~0.1 px от слоя рукава/брони.
        // Обычная рука x -3..1 (рукав -3.25..1.25), тонкая -2..1 (-2.25..1.25), z ±2 (рукав ±2.25).
        // Броня: по скриншотам видимая часть рукава брони сдвинута к телу примерно на 0.5 px относительно ванильных -4..2,
        // поэтому кольцо сдвинуто вправо; на грудь (торс в броне с x ≈ 0.5) повязку не тянем.
        val xo: Float
        val xi: Float
        val zh: Float
        when {
            armored -> { xo = -3.4f; xi = 0.6f; zh = 2.9f }
            slim -> { xo = -2.15f; xi = 1.1f; zh = 2.15f }
            else -> { xo = -3.15f; xi = 1.1f; zh = 2.15f }
        }
        val cx = (xo + xi) / 2f

        matrixStack.pushPose()
        model.rightArm.translateAndRotate(matrixStack)

        // Одна пластина флага (вершины флага 20x40 уже в блоках: 1.25 x 2.5).
        // Задняя грань лежит на плоскости кольца, лицевая выступает на T пикселей.
        fun plate(x: Float, z: Float, deg: Float, width: Float) {
            matrixStack.pushPose()
            matrixStack.translate(x / 16.0, Y_TOP / 16.0, z / 16.0)
            matrixStack.mulPose(Axis.YP.rotationDegrees(deg))
            matrixStack.translate(0.0, 0.0, T / 16.0)
            matrixStack.scale(width / 20f, HEIGHT / 40f, T)
            BannerRenderer.renderPatterns(
                matrixStack,
                renderTypeBuffer,
                light,
                OverlayTexture.NO_OVERLAY,
                flag,
                ModelBakery.BANNER_BASE,
                true,
                patterns
            )
            matrixStack.popPose()
        }

        // Четыре пластины замыкают кольцо без зазоров: углы закрывают передняя и задняя
        plate(xo, 0f, 90f, 2f * zh)                 // наружная сторона
        plate(xi, 0f, -90f, 2f * zh)                // внутренняя сторона
        plate(cx, -zh, 0f, (xi - xo) + 2f * T)      // передняя
        plate(cx, zh, 180f, (xi - xo) + 2f * T)     // задняя

        matrixStack.popPose()
    }

    companion object {
        private const val T = 0.2f      // толщина ткани, пикселей
        private const val HEIGHT = 3.5f // высота повязки, пикселей
        private const val Y_TOP = 1f    // верхний край ниже плечевого сустава
    }
}
