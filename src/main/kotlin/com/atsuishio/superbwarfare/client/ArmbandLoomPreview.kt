package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.item.curio.ArmbandItem
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.gui.screens.inventory.LoomScreen
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.renderer.blockentity.BannerRenderer
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.client.resources.model.ModelBakery
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.block.entity.BannerBlockEntity
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.ScreenEvent
import net.minecraftforge.eventbus.api.SubscribeEvent

/**
 * Ткацкий станок рисует результат как высокий флаг. Для повязки поверх него рисуется короткая повязка:
 * флаг закрашивается куском фона станка, затем тот же узор выводится сжатым до пропорций повязки
 * (как на плече: ширина 4.5 : высота 3.5).
 */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(value = [Dist.CLIENT])
object ArmbandLoomPreview {
    private val BG = ResourceLocation("textures/gui/container/loom.png")
    private val flag: ModelPart by lazy { mc.entityModels.bakeLayer(ModelLayers.BANNER).getChild("flag") }

    // Размеры и положение предпросмотра относительно левого верхнего угла окна станка (пиксели GUI)
    private const val W = 20f      // ширина повязки (рамка предпросмотра ~19 px)
    private const val H = 16f      // высота повязки
    private const val CX = 151.5f  // центр по X (центр рамки, где стоял флаг)
    private const val Y0 = 20.5f   // верхний край повязки (рамка по высоте j+9..j+48)

    @SubscribeEvent
    fun onRenderPost(event: ScreenEvent.Render.Post) {
        val screen = event.screen as? LoomScreen ?: return
        val stack = screen.menu.resultSlot.item
        val item = stack.item as? ArmbandItem ?: return
        val patterns = BannerBlockEntity.createPatterns(item.color, BannerBlockEntity.getItemPatterns(stack))

        val g = event.guiGraphics
        val pose = g.pose()
        val left = screen.guiLeft
        val top = screen.guiTop

        // 1. Закрашиваем ванильный флаг (он занимает x 141..161, y 8..48) куском фона станка
        pose.pushPose()
        pose.translate(0f, 0f, 10f)
        g.blit(BG, left + 139, top + 6, 139, 6, 24, 44)
        pose.popPose()

        // 2. Рисуем повязку: флаг 20x40 сжимается до W x H
        pose.pushPose()
        pose.translate((left + CX).toDouble(), (top + Y0).toDouble(), 20.0)
        pose.scale(16f * W / 20f, 16f * H / 40f, -16f)
        BannerRenderer.renderPatterns(
            pose,
            g.bufferSource(),
            15728880,
            OverlayTexture.NO_OVERLAY,
            flag,
            ModelBakery.BANNER_BASE,
            true,
            patterns
        )
        pose.popPose()
        g.flush()
    }
}
