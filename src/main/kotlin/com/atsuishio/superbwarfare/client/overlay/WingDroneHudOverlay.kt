package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.WingDroneWarningClient
import com.atsuishio.superbwarfare.client.WingDroneZoomHandler
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.SeekTool
import com.atsuishio.superbwarfare.tools.worldToScreen
import com.atsuishio.superbwarfare.tools.canBeSeen
import com.atsuishio.superbwarfare.tools.VectorTool.lerpGetEntityBoundingBoxCenter
import com.atsuishio.superbwarfare.client.overlay.IFFOverlay.FRIENDLY_INDICATOR
import net.minecraft.client.CameraType
import net.minecraft.util.Mth
import com.atsuishio.superbwarfare.client.RenderHelper
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import kotlin.math.abs

@OnlyIn(Dist.CLIENT)
object WingDroneHudOverlay : CommonOverlay("wing_drone_hud") {
    /** Масштаб центрального блока (лестница тангажа и дуги крена, текстуры A-10 hud_line_3p / roll_hud_3p). */
    private const val ATTITUDE_SCALE = 1.7f

    /** Масштаб шкал мощности и зума. */
    private const val GAUGE_SCALE = 0.6f

    /** Половина ширины лестницы тангажа: от неё в обе стороны отсчитывается зазор до шкал. */
    private const val LADDER_HALF = 96f * ATTITUDE_SCALE

    /** Одинаковый видимый зазор между краем лестницы и шкалой мощности (слева) / зума (справа). */
    private const val GAUGE_GAP = 12f

    private fun currentWingDrone(): WingDroneEntity? {
        val player = com.atsuishio.superbwarfare.tools.localPlayer ?: return null
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return null
        val tag = stack.tag ?: return null
        if (!tag.getBoolean(WingDroneMonitorItem.USING)) return null
        return WingDroneMonitorItem.findWingDrone(player.level(), stack)
    }

    private val TV_FRAME = loc("textures/overlay/wing_drone/tv_frame_clean.png")
    private val CROSSHAIR = loc("textures/overlay/vehicle/crosshair/third_camera.png")
    private val HUD_LINE_3P = loc("textures/overlay/vehicle/aircraft/hud_line_3p.png")
    private val ROLL_HUD_3P = loc("textures/overlay/vehicle/aircraft/roll_hud_3p.png")
    private val CROSSHAIR_3P = loc("textures/overlay/vehicle/crosshair/third_camera_2.png")
    private val DRONE_FOV = loc("textures/overlay/drone/drone_fov.png")
    private val DRONE_FOV_MOVE = loc("textures/overlay/drone/drone_fov_move.png")
    private val FRAME = loc("textures/overlay/frame/frame.png")

    /** Значок своего игрока при виде от третьего лица спереди (как в DroneHudOverlay). */
    private fun RenderContext.renderOperatorIndicator() {
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        if (player.position().canBeSeen()) {
            val target = player.vehicle ?: player
            val point = lerpGetEntityBoundingBoxCenter(target, partialTick).worldToScreen()
            RenderHelper.preciseBlit(
                guiGraphics, FRIENDLY_INDICATOR,
                Mth.clamp(point.x.toFloat() - 6, 0f, (screenWidth - 12).toFloat()),
                Mth.clamp(point.y.toFloat() - 6, 0f, (screenHeight - 12).toFloat()),
                0f, 0f, 12f, 12f, 12f, 12f
            )
        }
        RenderSystem.depthMask(true)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    /**
     * Рамка экрана как у FPV-дрона (DroneHudOverlay): прицел, телевизионная рамка и шкала зума справа.
     * Шкала двигается по тем же 23.8 пикселя на единицу, зум Wing Drone 1x-6x.
     */
    private fun RenderContext.renderFpvFrame() {
        // Как у FPV-дрона: рамка и шкала только от первого лица (и третьего сзади), иначе значок своего игрока
        val camType = mc.options.cameraType
        if (camType != CameraType.FIRST_PERSON && camType != CameraType.THIRD_PERSON_BACK) {
            renderOperatorIndicator()
            return
        }
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.blendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
        )
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        val zoom = WingDroneZoomHandler.getZoom()
        guiGraphics.blit(CROSSHAIR, screenWidth / 2 - 16, screenHeight / 2 - 16, 0f, 0f, 32, 32, 32, 32)
        // Шкала зума уменьшена. В текстуре drone_fov видимая часть начинается с 13 px (из 64), её левый край ставится на тот
        // же зазор от лестницы, что и шкала мощности слева.
        val z = GAUGE_SCALE
        val zoomX = screenWidth / 2f + LADDER_HALF + GAUGE_GAP - 13f * z
        val zoomY = screenHeight / 2f - 64f * z
        RenderHelper.preciseBlit(guiGraphics, DRONE_FOV, zoomX, zoomY, 0f, 0f, 64f * z, 129f * z, 64f * z, 129f * z)
        // Порядок как в DroneHudOverlay: ЭЛТ-полосы лежат поверх прицела и шкалы, но под бегунком и подписью зума
        renderTvScreen()
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.blendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
        )
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        RenderHelper.preciseBlit(
            guiGraphics, DRONE_FOV_MOVE, zoomX,
            (zoomY - (zoom - 1) * 23.8 * z).toFloat(), 0f, 0f, 64f * z, 129f * z, 64f * z, 129f * z
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((zoomX + 44f * z).toDouble(), (screenHeight / 2f + 56f * z - (zoom - 1) * 23.8 * z), 0.0)
        guiGraphics.pose().scale(0.75f, 0.75f, 1f)
        guiGraphics.drawString(mc.font, Component.literal(format1D(zoom, "x")), 0, 0, -1, false)
        guiGraphics.pose().popPose()
        RenderSystem.depthMask(true)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    /** Текстура ЭЛТ-экрана — та же самая, которую использует оригинальный FPV Drone HUD.
     * В центре у неё прозрачность, поэтому виньетка/затемнение картинки не накладывается;
     * остаются только характерные горизонтальные телевизионные полосы и чёрная внешняя рамка.
     */
    private fun RenderContext.renderTvScreen() {
        val camType = mc.options.cameraType
        if (camType != CameraType.FIRST_PERSON && camType != CameraType.THIRD_PERSON_BACK) return
        val addW = (screenWidth.toFloat() / screenHeight.coerceAtLeast(1)) * 48f
        val addH = (screenWidth.toFloat() / screenHeight.coerceAtLeast(1)) * 27f
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.defaultBlendFunc()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        RenderHelper.preciseBlit(
            guiGraphics, TV_FRAME,
            -addW / 2f, -addH / 2f, 10f,
            0f, 0f,
            screenWidth + addW, screenHeight + addH,
            screenWidth + addW, screenHeight + addH
        )
        RenderSystem.depthMask(true)
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    /** Монитор включён, а аппарат ещё лежит на пусковой: HUD упрощённый. */
    private fun currentLauncher(): com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity? {
        val player = com.atsuishio.superbwarfare.tools.localPlayer ?: return null
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return null
        val tag = stack.tag ?: return null
        if (!tag.getBoolean(WingDroneMonitorItem.USING) || !tag.getBoolean(WingDroneMonitorItem.LINKED)) return null
        val launcher = WingDroneMonitorItem.findLauncher(player.level(), stack) ?: return null
        return if (launcher.hasDrone()) launcher else null
    }

    /**
     * Шкала мощности слева от прицела (зеркально шкале зума справа): снизу красный, дальше оранжевый, жёлтый, зелёный и
     * ярко-зелёный. Заполнена до текущей мощности, незаполненная часть притушена. Под шкалой стоит подпись «ТЯГА» и словесный
     * уровень (без процентов).
     */
    private fun RenderContext.renderPowerGauge(percent: Int, takeoffMark: Int? = null) {
        val g = guiGraphics
        val font = mc.font
        val level = percent.coerceIn(0, 100)
        val colors = intArrayOf(0xE5323B, 0xFF8A1F, 0xF2D524, 0x4FD13A, 0x19F58B)
        val names = arrayOf(
            "hud.superbwarfare.wing_drone.power_level_1", "hud.superbwarfare.wing_drone.power_level_2",
            "hud.superbwarfare.wing_drone.power_level_3", "hud.superbwarfare.wing_drone.power_level_4",
            "hud.superbwarfare.wing_drone.power_level_5"
        )
        val barW = 5
        val segH = 14
        val barH = segH * colors.size
        val tick = 2
        // Внешний край рисок стоит на расстоянии GAUGE_GAP от лестницы - как видимый край шкалы зума справа
        val left = (screenWidth / 2f - LADDER_HALF - GAUGE_GAP).toInt() - tick - barW
        val bottom = screenHeight / 2 + barH / 2
        val top = bottom - barH
        val filled = (barH * level / 100)
        g.fill(left - 1, top - 1, left + barW + 1, bottom + 1, 0x99000000.toInt())
        for (i in colors.indices) {
            val segBottom = bottom - i * segH
            val segTop = segBottom - segH
            g.fill(left, segTop, left + barW, segBottom, (0x55 shl 24) or colors[i])
            val fillTop = maxOf(segTop, bottom - filled)
            if (fillTop < segBottom) g.fill(left, fillTop, left + barW, segBottom, (0xFF shl 24) or colors[i])
        }
        for (i in 1 until colors.size) {
            val ty = bottom - i * segH
            g.fill(left - tick, ty, left, ty + 1, 0xCCFFFFFF.toInt())
            g.fill(left + barW, ty, left + barW + tick, ty + 1, 0xCCFFFFFF.toInt())
        }
        val markerY = bottom - filled
        g.fill(left - 3, markerY, left + barW + 3, markerY + 1, -1)
        if (takeoffMark != null) {
            val my = bottom - barH * takeoffMark.coerceIn(0, 100) / 100
            for (k in 0..2) g.fill(left + barW + 3 + k, my - 2 + k, left + barW + 4 + k, my + 3 - k, 0xFFFFFFFF.toInt())
        }
        // подпись и словесный уровень под шкалой: мелким шрифтом, по центру шкалы
        val cx = left + barW / 2f
        val title = Component.translatable("hud.superbwarfare.wing_drone.power_label")
        val idx = (level * colors.size / 100).coerceIn(0, colors.size - 1)
        val levelName = Component.translatable(names[idx])
        g.pose().pushPose()
        g.pose().translate(cx.toDouble(), (bottom + 4).toDouble(), 0.0)
        g.pose().scale(0.6f, 0.6f, 1f)
        g.drawString(font, title, -font.width(title) / 2, 0, -1, false)
        g.drawString(font, levelName, -font.width(levelName) / 2, 10, (0xFF shl 24) or colors[idx], false)
        g.pose().popPose()
    }

    /**
     * Центральный блок как у A-10 в третьем лице: лестница тангажа по бокам (hud_line_3p), дуги крена (roll_hud_3p),
     * прицельная планка, которая наклоняется вместе с креном аппарата, скорость и вертикальная скорость сверху,
     * крен и высота слева от центра. Камера дрона стабилизирована по крену, поэтому крен виден только по планке.
     */
    private fun RenderContext.renderAttitude(wingDrone: WingDroneEntity) {
        val camType = mc.options.cameraType
        if (camType != CameraType.FIRST_PERSON && camType != CameraType.THIRD_PERSON_BACK) return
        val pose = guiGraphics.pose()
        val k = ATTITUDE_SCALE
        val x = screenWidth / 2f
        val y = screenHeight / 2f
        val pitch = Mth.lerp(partialTick, wingDrone.xRotO, wingDrone.xRot)
        val roll = wingDrone.getBank(partialTick)
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.blendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
        )
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        // pitch здесь - xRot (вниз положительный), как у A-10: v = 195 + 1.36 * pitch в текстуре 192x486
        RenderHelper.blit(
            pose, HUD_LINE_3P, x - 96f * k, y - 48f * k, 0f, (195f + 1.36f * pitch) * k,
            192f * k, 96f * k, 192f * k, 486f * k, -1
        )
        RenderHelper.blit(pose, ROLL_HUD_3P, x - 48f * k, y - 48f * k, 0f, 0f, 96f * k, 96f * k, 96f * k, 96f * k, -1)
        pose.pushPose()
        pose.rotateAround(com.mojang.math.Axis.ZP.rotationDegrees(roll), x, y, 0f)
        RenderHelper.preciseBlit(
            guiGraphics, CROSSHAIR_3P, x - 34f * k, y - 8.5f * k, 0f, 0f, 68f * k, 17f * k, 68f * k, 17f * k
        )
        pose.popPose()

        val font = mc.font
        val speedKmh = wingDrone.deltaMovement.length() * 72.0
        val vy = wingDrone.deltaMovement.y * 20.0
        pose.pushPose()
        pose.translate(x.toDouble(), y.toDouble(), 0.0)
        pose.scale(0.75f * k, 0.75f * k, 1f)
        guiGraphics.drawString(font, Component.literal(format0DSafe(speedKmh) + "km/h"), -60, -52, -1, false)
        val vText = Component.literal(format0DSafe(vy) + "m/s")
        guiGraphics.drawString(font, vText, 60 - font.width(vText), -52, -1, false)
        guiGraphics.drawString(font, Component.literal(format0DSafe(roll.toDouble()) + "°"), -42, -9, -1, false)
        guiGraphics.drawString(font, Component.literal(format0DSafe(wingDrone.y) + "m"), -42, 2, -1, false)
        pose.popPose()
        RenderSystem.depthMask(true)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    private fun format0DSafe(value: Double): String = Math.round(value).toString()

    private fun RenderContext.renderOnRail(launcher: com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity) {
        renderFpvFrame()
        val font = mc.font
        val white = 0xFFE8F0F2.toInt()
        val cyan = 0xFF72D7E8.toInt()
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.title"), 12, 12, cyan, false)
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.on_rail"), 12, 26, white, false)
        val engine = if (launcher.isEngineRunning()) "hud.superbwarfare.wing_drone.rail_engine_on" else "hud.superbwarfare.wing_drone.rail_engine_off"
        guiGraphics.drawString(font, Component.translatable(engine), 12, 38, white, false)
        // Мощность двигателя: то же место, что и в полёте (место «ПТР» у FPV). Взлёт автоматический, когда мощность
        // дойдёт до порога (Ctrl добавляет, Shift убавляет), поэтому подсказки про клавишу запуска нет.
        renderPowerGauge(launcher.getRailPower(), com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity.TAKEOFF_POWER)
    }

    override fun shouldRender(): Boolean = super.shouldRender() && (currentWingDrone() != null || currentLauncher() != null)

    override fun RenderContext.render() {
        val wingDrone = currentWingDrone()
        if (wingDrone == null) {
            currentLauncher()?.let { renderOnRail(it) }
            return
        }
        renderFpvFrame()
        renderAttitude(wingDrone)
        val graphics = guiGraphics
        val font = mc.font
        // Раскладка как у FPV Drone (DroneHudOverlay): левая колонка начинается там же, где у FPV «ЗДР» (центр - 77, центр + 33),
        // строки идут вниз с шагом 9 px; МОЩНОСТЬ стоит там же, где у FPV «ПТР» (центр + 12, центр - 37).
        val x = screenWidth / 2 - 77
        val y = screenHeight / 2 + 33
        val white = -1
        val warning = 0xFFFF5555.toInt()

        val look = wingDrone.lookAngle.normalize()
        val start = wingDrone.position().add(0.0, 0.35, 0.0)
        val end = start.add(look.scale(512.0))
        val hit = wingDrone.level().clip(
            ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, wingDrone)
        )
        val blockRange = if (hit.type == net.minecraft.world.phys.HitResult.Type.MISS) {
            512.0
        } else start.distanceTo(hit.location)
        val lookingEntity = SeekTool.seekLivingEntity(wingDrone, 512.0, 2.0 / WingDroneZoomHandler.getZoom().coerceAtLeast(1.0))
        val objectRange = lookingEntity?.let { wingDrone.distanceTo(it).toDouble() } ?: blockRange

        // Потеря сигнала как у FPV Drone (DroneHudOverlay): красная надпись «ПОТЕРЯ СИГНАЛА» над прицелом, когда до предела
        // дальности остаётся меньше 48 блоков, и красные «ДАЛЬН»/«ДИСТ». Предел берётся с сервера (CONTROL_RANGE), метрика
        // та же, что на сервере (max по X и Z).
        val state = wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE)
        val operatorDistance = player.position().subtract(wingDrone.position()).horizontalDistance()
        val controlRange = wingDrone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        val serverDistance = maxOf(abs(player.x - wingDrone.x), abs(player.z - wingDrone.z))
        val signalWarning = state != 0 || (controlRange > 0.0 && serverDistance > controlRange - 48)
        val infoColor = if (signalWarning) -65536 else white
        if (signalWarning) {
            graphics.drawString(
                font, Component.translatable("tips.superbwarfare.drone.warning"),
                screenWidth / 2 - 18, screenHeight / 2 - 47, -65536, false
            )
        }

        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.alt", format1D(wingDrone.y)),
            x, y, white, false
        )
        graphics.drawString(
            font,
            Component.translatable("hud.superbwarfare.wing_drone.speed", format1D(wingDrone.deltaMovement.length() * 20.0)),
            x, y + 9, white, false
        )
        val engineStalled = wingDrone.getEngineState() != WingDroneEntity.ENGINE_RUNNING
        renderPowerGauge(wingDrone.entityData.get(WingDroneEntity.ENGINE_POWER))
        if (engineStalled) {
            graphics.drawString(
                font, Component.translatable("hud.superbwarfare.wing_drone.engine_stalled"),
                screenWidth / 2 + 12, screenHeight / 2 - 37, warning, false
            )
        }
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.from_launch", format1D(wingDrone.getFlightDistance())),
            x, y + 27, white, false
        )
        val rangeText = Component.translatable(
            "hud.superbwarfare.wing_drone.range",
            if (objectRange >= 512.0) "---" else format1D(objectRange)
        )
        lookingEntity?.let { rangeText.append("  ").append(it.displayName) }
        // Дальность и расстояние до оператора стоят там же, где у FPV-дрона: вокруг прицела
        graphics.drawString(font, rangeText, screenWidth / 2 + 12, screenHeight / 2 - 28, infoColor, false)
        graphics.drawString(
            font,
            Component.translatable("tips.superbwarfare.drone.distance").append(Component.literal(format1D(operatorDistance, "m"))),
            screenWidth / 2 + 10, screenHeight / 2 + 33, infoColor, false
        )

        val ground = WingDroneWarningClient.heightAboveGround
        graphics.drawString(
            font,
            Component.translatable("hud.superbwarfare.wing_drone.above_ground", if (ground < 0.0) "---" else format1D(ground)),
            x, y + 18, if (WingDroneWarningClient.lowAltitude) warning else white, false
        )

        // Game HUD markers for visible hostile living entities around the aircraft.
        for (target in SeekTool.seekLivingEntities(wingDrone, 256.0, 30.0)) {
            val targetPos = Vec3(
                target.x,
                target.y + target.eyeHeight,
                target.z
            )
            val screenPos = targetPos.worldToScreen()
            if (screenPos.z > 0.0 && screenPos.x in 4.0..(screenWidth - 4.0).toDouble()
                && screenPos.y in 4.0..(screenHeight - 4.0).toDouble()
            ) {
                val markerX = screenPos.x.toInt()
                val markerY = screenPos.y.toInt()
                // Только рамка: расстояние до цели рядом с ней не пишется
                RenderHelper.blit(graphics.pose(), FRAME, markerX - 12f, markerY - 12f, 0f, 0f, 24f, 24f, 24f, 24f, 1f)
            }
        }

        val centerX = screenWidth / 2
        val centerY = screenHeight / 2
        // Мигающие предупреждения над прицелом
        if (WingDroneWarningClient.blinkOn()) {
            if (WingDroneWarningClient.lowAltitude) {
                val label = Component.translatable("hud.superbwarfare.wing_drone.low_altitude")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 59, warning, false)
            }
        }
    }
}
