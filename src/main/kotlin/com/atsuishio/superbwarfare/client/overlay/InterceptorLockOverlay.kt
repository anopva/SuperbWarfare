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
    private const val COLOR_LOCK_DIM = 0xFF992020.toInt()

    /** Сколько тиков дрон может «искать» без захвата, прежде чем HUD сочтёт его зависшим (30 с; запасная защита, основная — InterceptorDroneWatchdog на сервере) */
    private const val HUD_STALE_TICKS = 600L

    /** Игровое время клиента, когда HUD впервые увидел дрон (по id сущности) */
    private val firstSeen = HashMap<Int, Long>()

    override fun shouldRender(): Boolean {
        if (MiscConfig.HIDE_COMBAT_HUD.get()) return false
        return super.shouldRender()
    }

    override fun RenderContext.render() {
        val level = player.level()

        // Свои дроны в полёте: захватившие цель важнее ищущих
        var best: InterceptorDroneEntity? = null
        val clientLevel = mc.level ?: return
        val now = clientLevel.gameTime
        // забываем дронов, которых уже нет
        firstSeen.keys.removeIf { clientLevel.getEntity(it) !is InterceptorDroneEntity }
        for (e in clientLevel.entitiesForRendering()) {
            if (e !is InterceptorDroneEntity || e.isRemoved || e.ownerEntityId != player.id) continue
            // дрон «ищет» подозрительно долго (завис на сервере): HUD его не показывает, чтобы не висел вечно
            val seen = firstSeen.getOrPut(e.id) { now }
            if (e.lockTargetId < 0 && now - seen > HUD_STALE_TICKS) continue
            if (best == null || (best.lockTargetId < 0 && e.lockTargetId >= 0)) best = e
        }
        val drone = best
        if (drone == null) {
            // дрон ещё на пусковой: идёт раскрутка винтов, показываем обратный отсчёт до отделения
            val held = player.mainHandItem
            // пусковая в руке: плашка с режимом выбора цели (Shift + колёсико), как HUD у оружия
            if (held.item is InterceptorItem) {
                val mode = (held.tag?.getInt(InterceptorItem.TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
                    .coerceIn(InterceptorDroneEntity.TARGET_MODE_ALL, InterceptorDroneEntity.TARGET_MODE_LAST)
                drawModeLabel(guiGraphics, mc.font, mode)
                // дрон ещё на пусковой: идёт раскрутка винтов, под режимом цели показываем обратный отсчёт до отделения
                if (InterceptorItem.isSpinningUp(held)) {
                    val start = held.tag?.getLong(InterceptorItem.TAG_SPINUP_START) ?: 0L
                    val t = (mc.level?.gameTime ?: 0L) + partialTick
                    val left = ((InterceptorItem.SPINUP_TICKS - (t - start)) / 20f).coerceAtLeast(0f)
                    drawStatusPanel(
                        guiGraphics, mc.font,
                        Component.translatable("hud.superbwarfare.interceptor.status.spinup", String.format("%.1f", left)),
                        Component.translatable("hud.superbwarfare.interceptor.status.spinup", "00.0"),
                        COLOR_SEARCH
                    )
                }
            }
            return
        }

        val g = guiGraphics
        val font = mc.font

        drawModeLabel(g, font, drone.hudTargetMode)
        val time = (mc.level?.gameTime ?: 0L) + partialTick

        val target = if (drone.lockTargetId >= 0) level.getEntity(drone.lockTargetId) else null

        if (drone.isOutOfFuel) {
            val lost = Component.translatable("hud.superbwarfare.interceptor.status.lost")
            drawStatusPanel(g, font, lost, lost, COLOR_LOST)
            return
        }

        if (target == null) {
            // поиск: мигающие точки после надписи (ширина плашки считается по полной строке, чтобы она не «дышала»)
            val dots = ".".repeat(1 + ((time / 6f).toInt() % 3))
            val base = Component.translatable("hud.superbwarfare.interceptor.status.searching")
            drawStatusPanel(g, font, base.copy().append(dots), base.copy().append("..."), COLOR_SEARCH)
            return
        }

        val dronePos = drone.getPosition(partialTick)
        val targetPos = target.getPosition(partialTick).add(0.0, target.bbHeight / 2.0, 0.0)
        val dist = targetPos.distanceTo(dronePos)

        // статус: мигание (яркий/тусклый цвет) ускоряется по мере сближения; в той же плашке — дистанция дрон -> цель
        val blinkPeriod = Mth.clamp(dist / 4.0, 2.0, 10.0).toFloat()
        val visible = ((time / blinkPeriod).toInt() % 2) == 0
        fun lockText(d: String) = Component.translatable("hud.superbwarfare.interceptor.status.locked")
            .append("  ")
            .append(Component.translatable("hud.superbwarfare.interceptor.distance", d))
        drawStatusPanel(g, font, lockText(dist.toInt().toString()), lockText("0000"), if (visible) COLOR_LOCK else COLOR_LOCK_DIM)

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

    /**
     * Плашка статуса перехватчика — под плашкой режима цели (та же ширина отступа, тот же стиль), слева сверху.
     * [widthText] — самая длинная возможная строка, по ней считается ширина, чтобы плашка не дёргалась.
     */
    private fun drawStatusPanel(g: GuiGraphics, font: net.minecraft.client.gui.Font, text: Component, widthText: Component, color: Int) {
        val x = 8
        val y = 8 + 17 + 4
        val w = font.width(widthText) + 12
        g.fill(x, y, x + w, y + 17, 0xA9000000.toInt())
        g.fill(x, y, x + 2, y + 17, color)
        g.drawString(font, text, x + 7, y + 5, color, false)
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
