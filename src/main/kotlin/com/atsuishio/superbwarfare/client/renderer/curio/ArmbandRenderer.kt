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
        // внешняя грань руки в пикселях модели (минус = наружу)
        val outer = when {
            armored -> -4.45f
            slim -> -2.25f
            else -> -3.25f
        }

        matrixStack.pushPose()
        model.rightArm.translateAndRotate(matrixStack)
        matrixStack.translate((outer + 0.10f) / 16.0, 0.5 / 16.0, 0.0)
        // лицевая сторона флага смотрит наружу от плеча
        matrixStack.mulPose(Axis.YP.rotationDegrees(90f))
        // флаг 20x40 -> повязка 3x6 пикселей
        val s = 0.15f / 16f
        matrixStack.scale(s, s, s)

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
}
