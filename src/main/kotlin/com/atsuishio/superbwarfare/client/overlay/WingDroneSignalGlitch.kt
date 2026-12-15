package com.atsuishio.superbwarfare.client.overlay

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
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
import java.util.Random
import kotlin.math.sin

/**
 * Помехи при слабом сигнале как в обычном аналоговом видеоканале: сама картинка расплывается и «рвётся», а не
 * закрывается серым или чёрным. Кадр мира копируется в текстуру и рисуется заново полосами с горизонтальным сдвигом строк,
 * поверх идёт мягкое двоение (размытие) и редкие белые штрихи и точки. Цвета не искажаются: красно-голубого разъезда каналов
 * и цветных вставок нет. Рисуется ПОСЛЕ HUD дрона и искажает готовый кадр целиком, поэтому HUD плывёт вместе с картинкой мира.
 *
 * Сила [draw] от 0 до 1 растёт линейно с каждым блоком за 20 блоков до предела связи (см. WingDroneHudOverlay).
 * Это же IGuiOverlay, который каждый кадр следит, рисовались ли помехи, и освобождает текстуру кадра, когда они не нужны.
 */
@OnlyIn(Dist.CLIENT)
object WingDroneSignalGlitch : IGuiOverlay {
    const val ID = "wing_drone_signal_glitch"

    /** Высота полосы сдвига строк в пикселях интерфейса. */
    private const val BAND = 3

    /** Сила помех, с которой включается двоение (ниже оно с alpha < 0,06 почти не видно). */
    private const val GHOST_MIN_STRENGTH = 0.18f

    /** Через сколько кадров без помех освободить текстуру кадра. */
    private const val IDLE_FRAMES_BEFORE_RELEASE = 90

    private var snapshot: TextureTarget? = null
    private var usedThisFrame = false
    private var idleFrames = 0

    // Случайная часть (рябь, рваные блоки) пересчитывается ~25 раз в секунду, чтобы картинка не мельтешила на высоком FPS.
    // Плавная волна «плавания» считается каждый кадр от реального времени, поэтому движение не рывками, а ровное.
    private var shifts = FloatArray(0)
    private var ripple = FloatArray(0)
    private var tearDir = FloatArray(0)
    private var tears = BooleanArray(0)
    private var seedStep = Long.MIN_VALUE

    override fun render(gui: ForgeGui, guiGraphics: GuiGraphics, partialTick: Float, screenWidth: Int, screenHeight: Int) {
        if (usedThisFrame) {
            usedThisFrame = false
            idleFrames = 0
        } else if (snapshot != null && ++idleFrames > IDLE_FRAMES_BEFORE_RELEASE) {
            release()
        }
    }

    @JvmStatic
    fun release() {
        snapshot?.destroyBuffers()
        snapshot = null
        idleFrames = 0
    }

    private fun capture(): TextureTarget? {
        return try {
            val main = Minecraft.getInstance().mainRenderTarget
            val w = main.width
            val h = main.height
            var target = snapshot
            if (target == null || target.width != w || target.height != h) {
                target?.destroyBuffers()
                target = TextureTarget(w, h, false, Minecraft.ON_OSX)
                // Линейная фильтрация: дробные сдвиги строк дают мягкое расплывание, а не ступеньки пикселей
                target.setFilterMode(GL11.GL_LINEAR)
                snapshot = target
            }
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId)
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId)
            GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST)
            main.bindWrite(false)
            target
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Сдвиги полос на этот кадр. [k] от 0 до 1. Случайная часть (рябь, рваные блоки) меняется ~25 раз в секунду (по шагу времени),
     * волна считается каждый кадр от реального времени. Сила [k] применяется каждый кадр, поэтому помехи нарастают плавно.
     */
    private fun updateShifts(bands: Int, w: Int, k: Float) {
        val now = System.nanoTime()
        val step = now / 40_000_000L
        if (shifts.size != bands) {
            shifts = FloatArray(bands)
            ripple = FloatArray(bands)
            tearDir = FloatArray(bands)
            tears = BooleanArray(bands)
            seedStep = Long.MIN_VALUE
        }
        if (step != seedStep) {
            seedStep = step
            val rnd = Random(step)
            var tearLeft = 0
            var dir = 0f
            for (i in 0 until bands) {
                ripple[i] = rnd.nextGaussian().toFloat() * 1.3f
                // Рваные блоки: несколько соседних полос уезжают вбок целиком (вероятность растёт быстрее силы)
                if (tearLeft == 0 && rnd.nextFloat() < 0.02f + 0.07f * k) {
                    tearLeft = 1 + rnd.nextInt(5)
                    dir = (rnd.nextFloat() - 0.5f) * 2f
                }
                if (tearLeft > 0) {
                    tears[i] = true
                    tearDir[i] = dir
                    tearLeft--
                } else {
                    tears[i] = false
                    tearDir[i] = 0f
                }
            }
        }
        val t = now * 1.0e-9
        val tearScale = w * 0.07f * k
        for (i in 0 until bands) {
            // Лёгкая волна по вертикали: картинка «плывёт» (плавно, каждый кадр)
            var s = (sin(i * 0.21 + t * 5.0) * 3.2 * k + sin(i * 0.07 - t * 2.3) * 2.3 * k).toFloat()
            s += ripple[i] * k
            s += tearDir[i] * tearScale
            shifts[i] = s
        }
    }

    /**
     * Рисует искажённый кадр поверх мира. Вызывается из WingDroneHudOverlay после отрисовки HUD дрона: искажается и мир, и HUD.
     * [k] от 0 до 1: 0 нет помех, 1 максимум (картинка при этом остаётся различимой).
     */
    @JvmStatic
    fun draw(g: GuiGraphics, w: Int, h: Int, k: Float) {
        if (k <= 0.005f || w <= 0 || h <= 0) return
        usedThisFrame = true
        // Всё, что HUD успел поставить в очередь отрисовки (текст, шкалы), должно попасть в кадр до копирования
        g.flush()
        val target = capture() ?: return
        val bands = (h + BAND - 1) / BAND
        updateShifts(bands, w, k)

        g.flush()
        val m = g.pose().last().pose()
        val wf = w.toFloat()
        val hf = h.toFloat()
        RenderSystem.disableDepthTest()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.setShaderTexture(0, target.colorTextureId)
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        // Один обычный проход: кадр полосами со сдвигом строк, цвета не трогаем. Смешивание выключено, кадр просто перезаписывается
        RenderSystem.disableBlend()
        drawBands(m, wf, hf, 0f, 1f)

        // Мягкое двоение по горизонтали: изображение «размазывается», как при плохом приёме.
        // При слабых помехах оно почти прозрачно (alpha = 0,32k), поэтому два дорогих полноэкранных прохода со смешиванием пропускаем.
        if (k >= GHOST_MIN_STRENGTH) {
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            val ghost = 0.32f * k
            val spread = 2f + 8f * k
            RenderSystem.setShaderColor(1f, 1f, 1f, ghost)
            drawBands(m, wf, hf, -spread, 0.5f)
            RenderSystem.setShaderColor(1f, 1f, 1f, ghost)
            drawBands(m, wf, hf, spread, 0.5f)
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        }

        drawStreaks(g, w, h, k)
    }

    /** Рисует кадр полосами: каждая полоса сдвинута на свой [shifts] плюс общий [extra]; [factor] ослабляет сдвиги для двоения. */
    private fun drawBands(m: org.joml.Matrix4f, w: Float, h: Float, extra: Float, factor: Float) {
        val buf: BufferBuilder = Tesselator.getInstance().builder
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX)
        for (i in shifts.indices) {
            val y0 = (i * BAND).toFloat()
            val y1 = minOf(y0 + BAND, h)
            val s = shifts[i] * factor + if (tears[i]) extra * 2.2f else extra
            val dx0 = maxOf(0f, s)
            val dx1 = minOf(w, w + s)
            if (dx1 <= dx0) continue
            val u0 = (dx0 - s) / w
            val u1 = (dx1 - s) / w
            // Текстура кадра перевёрнута по вертикали
            val vt = 1f - y0 / h
            val vb = 1f - y1 / h
            buf.vertex(m, dx0, y1, 0f).uv(u0, vb).endVertex()
            buf.vertex(m, dx1, y1, 0f).uv(u1, vb).endVertex()
            buf.vertex(m, dx1, y0, 0f).uv(u1, vt).endVertex()
            buf.vertex(m, dx0, y0, 0f).uv(u0, vt).endVertex()
        }
        BufferUploader.drawWithShader(buf.end())
    }

    /** Редкие тонкие белые штрихи и светлые/тёмные точки, как обычная рябь на экране. Прозрачные, цветных вставок нет. */
    private fun drawStreaks(g: GuiGraphics, w: Int, h: Int, k: Float) {
        val rnd = Random(seedStep * 31L + 7L)
        val streaks = (2 + 8 * k).toInt()
        for (i in 0 until streaks) {
            val y = rnd.nextInt(h)
            val len = (w * (0.06f + rnd.nextFloat() * 0.3f * k)).toInt().coerceAtLeast(8)
            val x = rnd.nextInt(w)
            val a = (0x30 + rnd.nextInt(0x40)) * (0.4f + 0.6f * k)
            g.fill(x, y, minOf(w, x + len), y + 1 + rnd.nextInt(2), (a.toInt().coerceIn(0, 255) shl 24) or 0xFFFFFF)
        }
        val specks = (40 * k + 70 * k * k).toInt()
        for (i in 0 until specks) {
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val len = 1 + rnd.nextInt(4)
            val light = rnd.nextInt(3) != 0
            val a = 0x50 + rnd.nextInt(0x50)
            g.fill(x, y, minOf(w, x + len), y + 1, (a shl 24) or if (light) 0xF0F0F0 else 0x202020)
        }
        g.flush()
    }
}
