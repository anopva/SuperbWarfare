package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.worldToScreen
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * HUD владельца дрона-перехватчика: статус наведения вверху экрана и рамка на захваченной цели.
 *
 * Показывает: «ПОИСК ЦЕЛИ» (янтарный, мигают точки) → «ЗАХВАТ» (красный, мигает чаще по мере сближения)
 * и дистанцию дрон → цель; если мотор заглох — «ЦЕЛЬ НЕ НАЙДЕНА». Работает, пока дрон игрока в полёте,
 * независимо от того, что у игрока в руках. Звук (пинг при поиске, писк при сопровождении) играет сервер.
 */
@OnlyIn(Dist.CLIENT)
object InterceptorLockOverlay : CommonOverlay("interceptor_lock") {
    private const val COLOR_SEARCH = 0xFFFFC040.toInt()
    private const val COLOR_LOCK = 0xFFFF3030.toInt()
    private const val COLOR_LOST = 0xFF909090.toInt()

    override fun shouldRender(): Boolean {
        if (MiscConfig.HIDE_COMBAT_HUD.get()) return false
        return super.shouldRender()
    }

    override fun RenderContext.render() {
        val level = player.level()

        // Свои дроны в полёте: захватившие цель важнее ищущих
        var best: InterceptorDroneEntity? = null
        for (e in mc.level?.entitiesForRendering() ?: return) {
            if (e !is InterceptorDroneEntity || e.isRemoved || e.ownerEntityId != player.id) continue
            if (best == null || (best.lockTargetId < 0 && e.lockTargetId >= 0)) best = e
        }
        val drone = best
        if (drone == null) {
            // дрон ещё на пусковой: идёт раскрутка винтов, показываем обратный отсчёт до отделения
            val held = player.mainHandItem
            if (held.item is InterceptorItem && InterceptorItem.isSpinningUp(held)) {
                val start = held.tag?.getLong(InterceptorItem.TAG_SPINUP_START) ?: 0L
                val now = (mc.level?.gameTime ?: 0L) + partialTick
                val left = ((InterceptorItem.SPINUP_TICKS - (now - start)) / 20f).coerceAtLeast(0f)
                guiGraphics.drawCenteredString(
                    mc.font,
                    Component.translatable("hud.superbwarfare.interceptor.spinup", String.format("%.1f", left)),
                    screenWidth / 2, (screenHeight * 0.18f).toInt(), COLOR_SEARCH
                )
            }
            // пусковая в руке: плашка с режимом выбора цели (Shift + колёсико), как HUD у оружия
            if (held.item is InterceptorItem) {
                val mode = (held.tag?.getInt(InterceptorItem.TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
                    .coerceIn(InterceptorDroneEntity.TARGET_MODE_ALL, InterceptorDroneEntity.TARGET_MODE_LAST)
                drawModeLabel(guiGraphics, mc.font, mode)
            }
            return
        }

        val g = guiGraphics
        val font = mc.font
        val cx = screenWidth / 2

        drawModeLabel(g, font, drone.hudTargetMode)
        val y0 = (screenHeight * 0.18f).toInt()
        val time = (mc.level?.gameTime ?: 0L) + partialTick

        val target = if (drone.lockTargetId >= 0) level.getEntity(drone.lockTargetId) else null

        if (drone.isOutOfFuel) {
            g.drawCenteredString(font, Component.translatable("hud.superbwarfare.interceptor.lost"), cx, y0, COLOR_LOST)
            return
        }

        if (target == null) {
            // поиск: мигающие точки после надписи
            val dots = ".".repeat(1 + ((time / 6f).toInt() % 3))
            g.drawCenteredString(
                font,
                Component.translatable("hud.superbwarfare.interceptor.searching").append(dots),
                cx, y0, COLOR_SEARCH
            )
            return
        }

        val dronePos = drone.getPosition(partialTick)
        val targetPos = target.getPosition(partialTick).add(0.0, target.bbHeight / 2.0, 0.0)
        val dist = targetPos.distanceTo(dronePos)

        // статус: мигание ускоряется по мере сближения
        val blinkPeriod = Mth.clamp(dist / 4.0, 2.0, 10.0).toFloat()
        val visible = ((time / blinkPeriod).toInt() % 2) == 0
        if (visible) {
            g.drawCenteredString(font, Component.translatable("hud.superbwarfare.interceptor.locked"), cx, y0, COLOR_LOCK)
        }
        g.drawCenteredString(
            font,
            Component.translatable("hud.superbwarfare.interceptor.distance", dist.toInt()),
            cx, y0 + 11, COLOR_LOCK
        )

        // рамка на цели
        val p = targetPos.worldToScreen()
        if (p.z <= 0.0) return
        val camDist = targetPos.distanceTo(cameraPos)
        val half = Mth.clamp(160.0 / (camDist + 4.0), 8.0, 26.0).toInt()
        drawBrackets(g, p.x.toInt(), p.y.toInt(), half, COLOR_LOCK)
    }

    /** Плашка «РЕЖИМ ЦЕЛИ: ...» в левом верхнем углу */
    private fun drawModeLabel(g: GuiGraphics, font: net.minecraft.client.gui.Font, mode: Int) {
        val modeLabel = Component.translatable(
            "hud.superbwarfare.interceptor.mode",
            Component.translatable(InterceptorDroneEntity.targetModeKey(mode))
        )
        val modeX = 8
        val modeY = 8
        val modeWidth = font.width(modeLabel) + 12
        g.fill(modeX, modeY, modeX + modeWidth, modeY + 17, 0xA9000000.toInt())
        g.fill(modeX, modeY, modeX + 2, modeY + 17, 0xFFFFC040.toInt())
        g.drawString(font, modeLabel, modeX + 7, modeY + 5, 0xFFFFD080.toInt(), false)
    }

    /** Четыре уголка вокруг точки (x, y); [half] — половина стороны рамки, длина уголка — треть стороны */
    private fun drawBrackets(g: GuiGraphics, x: Int, y: Int, half: Int, color: Int) {
        val len = Mth.clamp(half / 2, 3, 10)
        val l = x - half
        val r = x + half
        val t = y - half
        val b = y + half
        // верх-лево
        g.fill(l, t, l + len, t + 1, color); g.fill(l, t, l + 1, t + len, color)
        // верх-право
        g.fill(r - len, t, r, t + 1, color); g.fill(r - 1, t, r, t + len, color)
        // низ-лево
        g.fill(l, b - 1, l + len, b, color); g.fill(l, b - len, l + 1, b, color)
        // низ-право
        g.fill(r - len, b - 1, r, b, color); g.fill(r - 1, b - len, r, b, color)
    }
}
