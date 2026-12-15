package com.atsuishio.superbwarfare.client.overlay

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.gui.overlay.ForgeGui
import net.minecraftforge.client.gui.overlay.IGuiOverlay
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30

/**
 * Быстрое плавное переключение тепловизора: в момент нажатия копируется последний кадр, и поверх нового (уже
 * переключённого) изображения он за ~0,3 с растворяется. Рисуется под HUD, поэтому надписи не двоятся.
 */
@OnlyIn(Dist.CLIENT)
object WingDroneThermalFade : IGuiOverlay {
    const val ID = "wing_drone_thermal_fade"
    private const val DURATION_MS = 300.0

    private var snapshot: TextureTarget? = null
    private var startNanos = 0L
    private var fading = false

    @JvmStatic
    fun capture() {
        try {
            val main = Minecraft.getInstance().mainRenderTarget
            val w = main.width
            val h = main.height
            var target = snapshot
            if (target == null || target.width != w || target.height != h) {
                target?.destroyBuffers()
                target = TextureTarget(w, h, false, Minecraft.ON_OSX)
                snapshot = target
            }
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId)
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId)
            GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST)
            main.bindWrite(false)
            // Отсчёт затухания начинается с первого нарисованного кадра после переключения (см. render): долгий кадр,
            // в котором создаётся шейдерная цепочка, не съедает начало перехода
            startNanos = 0L
            fading = true
        } catch (_: Throwable) {
            fading = false
        }
    }

    override fun render(gui: ForgeGui, guiGraphics: GuiGraphics, partialTick: Float, screenWidth: Int, screenHeight: Int) {
        val target = snapshot ?: return
        if (!fading) return
        val now = System.nanoTime()
        if (startNanos == 0L) startNanos = now
        val p = (now - startNanos) / 1_000_000.0 / DURATION_MS
        if (p >= 1.0) {
            fading = false
            target.destroyBuffers()
            snapshot = null
            return
        }
        // Квадратичное затухание: сначала быстро, к концу мягко
        val alpha = ((1.0 - p) * (1.0 - p)).toFloat()
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableDepthTest()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.setShaderTexture(0, target.colorTextureId)
        RenderSystem.setShaderColor(1f, 1f, 1f, alpha)
        val m = guiGraphics.pose().last().pose()
        val w = screenWidth.toFloat()
        val h = screenHeight.toFloat()
        val buf = Tesselator.getInstance().builder
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX)
        // Текстура кадра перевёрнута по вертикали
        buf.vertex(m, 0f, h, 0f).uv(0f, 0f).endVertex()
        buf.vertex(m, w, h, 0f).uv(1f, 0f).endVertex()
        buf.vertex(m, w, 0f, 0f).uv(1f, 1f).endVertex()
        buf.vertex(m, 0f, 0f, 0f).uv(0f, 1f).endVertex()
        BufferUploader.drawWithShader(buf.end())
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }
}
