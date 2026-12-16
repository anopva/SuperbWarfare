package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.WingDroneControlClient
import com.atsuishio.superbwarfare.client.WingDroneKeyMappings
import com.atsuishio.superbwarfare.client.WingDroneThermalClient
import com.atsuishio.superbwarfare.client.WingDroneWarningClient
import com.atsuishio.superbwarfare.client.WingDroneZoomHandler
import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.SeekTool
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.worldToScreen
import com.atsuishio.superbwarfare.tools.canBeSeen
import com.atsuishio.superbwarfare.tools.VectorTool.lerpGetEntityBoundingBoxCenter
import com.atsuishio.superbwarfare.client.overlay.IFFOverlay.FRIENDLY_ARTILLERY
import com.atsuishio.superbwarfare.client.overlay.IFFOverlay.FRIENDLY_INDICATOR
import com.atsuishio.superbwarfare.item.misc.ArtilleryIndicatorItem
import com.atsuishio.superbwarfare.item.misc.firingParameters
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import net.minecraft.nbt.Tag
import net.minecraft.world.entity.Entity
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

@OnlyIn(Dist.CLIENT)
object WingDroneHudOverlay : CommonOverlay("wing_drone_hud") {
    /** Масштаб центрального блока: 1.0, как у A-10 в третьем лице (лестница тангажа 192x96 и дуги крена 96x96, текстуры hud_line_3p / roll_hud_3p). */
    private const val ATTITUDE_SCALE = 1f

    /** Масштаб шкал мощности и зума. */
    private const val GAUGE_SCALE = 0.6f

    /** Половина ширины лестницы тангажа: от неё в обе стороны отсчитывается зазор до шкал. */
    private const val LADDER_HALF = 96f * ATTITUDE_SCALE

    /** Одинаковый видимый зазор между краем лестницы и шкалой мощности (слева) / зума (справа). */
    private const val GAUGE_GAP = 12f
    /** На сколько пикселей опущен нижний левый блок текста (и температура двигателя, чтобы остаться на одной строке с ВЫРАВНИВАНИЕМ) */
    private const val HUD_TEXT_SHIFT_Y = 8
    /** Индикатор связи: высота полосок и нижняя граница блока (y), под ним начинаются подсказки клавиш. */
    private const val SIGNAL_BARS_HEIGHT = 9
    private const val SIGNAL_BARS_BLOCK_BOTTOM = 12 + SIGNAL_BARS_HEIGHT
    /** На сколько пикселей индикатор сдвинул вниз левый верхний текст (подсказки и предупреждения о повреждениях). */
    private const val SIGNAL_BARS_SHIFT = SIGNAL_BARS_HEIGHT + 6
    /** Зона высоты (блоков до потолка), на которой качество связи падает от 100% до 0 (по дальности — вся дальность управления). */
    private const val SIGNAL_ALTITUDE_ZONE = 80.0

    private fun currentWingDrone(): WingDroneEntity? {
        val player = com.atsuishio.superbwarfare.tools.localPlayer ?: return null
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return null
        val tag = stack.tag ?: return null
        if (!tag.getBoolean(WingDroneMonitorItem.USING)) return null
        return WingDroneMonitorItem.findWingDrone(player.level(), stack)
    }

    private val TV_FRAME = loc("textures/overlay/wing_drone/tv_frame_clean.png")
    private val HUD_LINE_3P = loc("textures/overlay/vehicle/aircraft/hud_line_3p.png")
    private val ROLL_HUD_3P = loc("textures/overlay/vehicle/aircraft/roll_hud_3p.png")
    private val CROSSHAIR_3P = loc("textures/overlay/vehicle/crosshair/third_camera_2.png")
    private val DRONE_FOV = loc("textures/overlay/drone/drone_fov.png")
    private val DRONE_FOV_MOVE = loc("textures/overlay/drone/drone_fov_move.png")
    private val FRAME = loc("textures/overlay/frame/frame.png")
    private val INDICATOR = loc("textures/overlay/spyglass/indicator.png")
    private val COMPASS = loc("textures/overlay/vehicle/base/compass.png")
    private val COMPASS_IND = loc("textures/overlay/vehicle/aircraft/compass_ind.png")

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
     * Рамка экрана как у FPV-дрона (DroneHudOverlay): телевизионная рамка и шкала зума справа.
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
        // Прицел FPV (third_camera.png) убран: в полёте остаётся только планка A-10 (CROSSHAIR_3P) из renderAttitude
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
     * Шкала мощности слева от прицела: тонкая одноцветная линейка без цветных сегментов. Ось с рисками через каждые 10%
     * (длиннее на 0/50/100), тонкая белая полоса заполнения до текущей мощности, треугольный указатель и мощность числом.
     * Над линейкой подпись «ТЯГА». На направляющей белая метка показывает порог взлёта.
     */
    private fun RenderContext.renderPowerGauge(
        percent: Int, takeoffMark: Int? = null,
        rpm: Int? = null, rpmTarget: Int = 0, rpmStateKey: String? = null
    ) {
        val g = guiGraphics
        val font = mc.font
        val level = percent.coerceIn(0, 100)
        val white = 0xFFFFFFFF.toInt()
        val dim = 0x99FFFFFF.toInt()
        val height = 100
        val axisX = (screenWidth / 2f - LADDER_HALF - GAUGE_GAP).toInt()
        val bottom = screenHeight / 2 + height / 2
        val top = bottom - height
        // Ось и риски
        g.fill(axisX, top, axisX + 1, bottom + 1, dim)
        for (i in 0..10) {
            val ty = bottom - i * height / 10
            val len = if (i % 5 == 0) 6 else 3
            g.fill(axisX - len, ty, axisX, ty + 1, dim)
        }
        // Заполнение до текущей мощности и указатель
        val levelY = bottom - height * level / 100
        g.fill(axisX + 2, levelY, axisX + 4, bottom + 1, white)
        for (k in 0..3) g.fill(axisX - 13 + k, levelY - 3 + k, axisX - 12 + k, levelY + 4 - k, white)
        if (takeoffMark != null) {
            val my = bottom - height * takeoffMark.coerceIn(0, 100) / 100
            for (k in 0..2) g.fill(axisX + 6 + k, my - 2 + k, axisX + 7 + k, my + 3 - k, white)
        }
        // Мощность числом слева от указателя и подпись над линейкой (мелким шрифтом)
        val value = Component.literal("$level%")
        val title = Component.translatable("hud.superbwarfare.wing_drone.power_label")
        g.pose().pushPose()
        g.pose().translate((axisX - 16).toDouble(), (levelY - 3).toDouble(), 0.0)
        g.pose().scale(0.75f, 0.75f, 1f)
        g.drawString(font, value, -font.width(value), 0, white, false)
        g.pose().popPose()
        g.pose().pushPose()
        g.pose().translate(axisX.toDouble(), (top - 10).toDouble(), 0.0)
        g.pose().scale(0.6f, 0.6f, 1f)
        g.drawString(font, title, -font.width(title) / 2, 0, white, false)
        g.pose().popPose()
        if (rpm != null && rpmStateKey != null) renderRpmIndicator(axisX, top, bottom, rpm, rpmTarget, rpmStateKey)
    }

    /**
     * Индикатор оборотов (оранжевый): тонкая полоска справа от шкалы тяги, белая риска на ней показывает целевые обороты,
     * под шкалой подпись «ОБОРОТЫ», число и режим (раскрутка / перезапуск / выбег). Рисуется только пока обороты
     * отличаются от цели (rpmStateKey != null), в установившемся полёте его нет.
     */
    private fun RenderContext.renderRpmIndicator(axisX: Int, top: Int, bottom: Int, rpm: Int, target: Int, stateKey: String) {
        val g = guiGraphics
        val orange = 0xFFFFAA00.toInt()
        val x = axisX + 11
        val height = bottom - top
        g.fill(x, top, x + 3, bottom + 1, 0x32FFFFFF)
        val ry = bottom - height * rpm.coerceIn(0, 100) / 100
        g.fill(x, ry, x + 3, bottom + 1, orange)
        val ty = bottom - height * target.coerceIn(0, 100) / 100
        g.fill(x - 2, ty, x + 5, ty + 1, -1)
        drawCentered(Component.translatable("hud.superbwarfare.wing_drone.rpm_label"), axisX, bottom + 8, 0.65f, orange)
        drawCentered(Component.literal("$rpm%"), axisX, bottom + 18, 0.75f, orange)
        drawCentered(Component.translatable("hud.superbwarfare.wing_drone.$stateKey"), axisX, bottom + 29, 0.6f, orange)
    }

    private fun RenderContext.drawCentered(text: Component, centerX: Int, y: Int, scale: Float, color: Int) {
        val g = guiGraphics
        g.pose().pushPose()
        g.pose().translate(centerX.toDouble(), y.toDouble(), 0.0)
        g.pose().scale(scale, scale, 1f)
        g.drawString(mc.font, text, -mc.font.width(text) / 2, 0, color, false)
        g.pose().popPose()
    }

    private var vsDroneId = -1
    /** Автопилот: высота и курс, взятые в момент включения (клиентская копия для HUD; регулирует сервер по своим тем же числам). */
    private var autopilotWasOn = false
    private var autopilotAltitude = 0.0
    private var autopilotHeading = 0f
    private var vsTick = 0
    private var vsLastY = 0.0
    private var vsValue = 0.0

    /**
     * Вертикальная скорость, м/с, по изменению высоты аппарата на клиенте (а не по deltaMovement, который приходит
     * от сервера отдельно и на HUD оставался нулём). Замер раз в тик, со сглаживанием: позиция догоняет сервер рывками.
     */
    private fun verticalSpeed(drone: WingDroneEntity): Double {
        val ticks = drone.tickCount - vsTick
        if (drone.id != vsDroneId || ticks < 0 || ticks > 20) {
            // Другой аппарат или HUD долго не рисовался: начинаем замер заново
            vsDroneId = drone.id
            vsValue = 0.0
        } else if (ticks == 0) {
            return vsValue
        } else {
            vsValue += ((drone.y - vsLastY) / ticks * 20.0 - vsValue) * 0.2
        }
        vsTick = drone.tickCount
        vsLastY = drone.y
        return vsValue
    }

    /**
     * Центральный блок как у A-10 в третьем лице: лестница тангажа по бокам (hud_line_3p), дуги крена (roll_hud_3p),
     * прицельная планка, которая наклоняется вместе с креном аппарата, скорость и вертикальная скорость сверху,
     * крен и высота слева от центра. По умолчанию картинка кренится вместе с аппаратом (config camera_roll = 1), планка тогда остаётся ровной относительно экрана; при camera_roll = 0 горизонт стабилизирован и крен виден только по планке.
     */
    private fun RenderContext.renderAttitude(wingDrone: WingDroneEntity) {
        renderAttitude(
            pitch = Mth.lerp(partialTick, wingDrone.xRotO, wingDrone.xRot),
            roll = wingDrone.getBank(partialTick),
            yaw = wingDrone.getYaw(partialTick),
            speedKmh = wingDrone.deltaMovement.length() * 72.0,
            vy = verticalSpeed(wingDrone),
            altitude = wingDrone.y
        )
    }

    /** Тот же центральный блок для аппарата на направляющей: тангаж и курс берутся с самой пусковой, крен и скорость нулевые. */
    private fun RenderContext.renderAttitudeOnRail(launcher: com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity) {
        renderAttitude(
            pitch = -launcher.getElevation(partialTick),
            roll = 0f,
            yaw = launcher.getAimYaw(partialTick),
            speedKmh = 0.0,
            vy = 0.0,
            altitude = launcher.y
        )
    }

    private fun RenderContext.renderAttitude(pitch: Float, roll: Float, yaw: Float, speedKmh: Double, vy: Double, altitude: Double) {
        val camType = mc.options.cameraType
        if (camType != CameraType.FIRST_PERSON && camType != CameraType.THIRD_PERSON_BACK) return
        val pose = guiGraphics.pose()
        val k = ATTITUDE_SCALE
        val x = screenWidth / 2f
        val y = screenHeight / 2f
        // Часть крена, которую уже несёт сама картинка камеры (config camera_roll): планку и ступени тангажа сводим к ней
        val pictureRoll = com.atsuishio.superbwarfare.client.WingDroneCameraClient.operatorRoll(player, partialTick)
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
        // Ступени тангажа лежат вдоль горизонта: если картинка кренится, они поворачиваются вместе с ним (против крена камеры)
        pose.pushPose()
        if (pictureRoll != 0f) pose.rotateAround(com.mojang.math.Axis.ZP.rotationDegrees(-pictureRoll), x, y, 0f)
        RenderHelper.blit(
            pose, HUD_LINE_3P, x - 96f * k, y - 48f * k, 0f, (195f + 1.36f * pitch) * k,
            192f * k, 96f * k, 192f * k, 486f * k, -1
        )
        pose.popPose()
        RenderHelper.blit(pose, ROLL_HUD_3P, x - 48f * k, y - 48f * k, 0f, 0f, 96f * k, 96f * k, 96f * k, 96f * k, -1)
        pose.pushPose()
        pose.rotateAround(com.mojang.math.Axis.ZP.rotationDegrees(roll - pictureRoll), x, y, 0f)
        RenderHelper.preciseBlit(
            guiGraphics, CROSSHAIR_3P, x - 34f * k, y - 8.5f * k, 0f, 0f, 68f * k, 17f * k, 68f * k, 17f * k
        )
        pose.popPose()

        // Компас как у A-10 (AircraftHud): полоса 256x16 из текстуры 512x16 сдвигается по курсу, сверху стоит указатель
        if (WingDroneClientConfig.SHOW_COMPASS.get()) {
            val stripY = (y - 122f).coerceAtLeast(14f)
            RenderHelper.blit(pose, COMPASS, x - 128f, stripY, 128f + 64f / 45f * yaw, 0f, 256f, 16f, 512f, 16f, -1)
            RenderHelper.blit(pose, COMPASS_IND, x - 4f, stripY - 8f, 0f, 0f, 8f, 8f, 8f, 8f, -1)
        }

        val font = mc.font
        pose.pushPose()
        pose.translate(x.toDouble(), y.toDouble(), 0.0)
        pose.scale(0.75f * k, 0.75f * k, 1f)
        guiGraphics.drawString(font, Component.literal(format0DSafe(speedKmh) + "km/h"), -60, -52, -1, false)
        val vText = Component.literal(format0DSafe(vy) + "m/s")
        guiGraphics.drawString(font, vText, 60 - font.width(vText), -52, -1, false)
        guiGraphics.drawString(font, Component.literal(format0DSafe(roll.toDouble()) + "°"), -42, -9, -1, false)
        guiGraphics.drawString(font, Component.literal(format0DSafe(altitude) + "m"), -42, 2, -1, false)
        if (WingDroneClientConfig.SHOW_COMPASS.get()) {
            // Тангаж числом (вверх положительный; xRot у A-10 растёт вниз) справа от центра, курс числом под полосой компаса
            val pitchText = Component.literal(format0DSafe(-pitch.toDouble()) + "°")
            guiGraphics.drawString(font, pitchText, 42 - font.width(pitchText), -9, -1, false)
        }
        pose.popPose()
        if (WingDroneClientConfig.SHOW_COMPASS.get()) {
            val heading = (((yaw + 180f) % 360f) + 360f) % 360f
            val headingText = Component.literal(String.format("%03d°", Math.round(heading) % 360))
            val stripY = (y - 122f).coerceAtLeast(14f)
            pose.pushPose()
            pose.translate(x.toDouble(), (stripY + 18f).toDouble(), 0.0)
            pose.scale(0.75f, 0.75f, 1f)
            guiGraphics.drawString(font, headingText, -font.width(headingText) / 2, 0, -1, false)
            pose.popPose()
        }
        RenderSystem.depthMask(true)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    private fun format0DSafe(value: Double): String = Math.round(value).toString()

    /**
     * Список клавиш в левом верхнем углу: «название: клавиша». Клавиши берутся из настроек управления (верно и после
     * переназначения). Включённые режимы подсвечиваются зелёным.
     */
    private fun RenderContext.renderKeyHints(startY: Int) {
        val g = guiGraphics
        val font = mc.font
        val on = 0xFF55FF55.toInt()
        class Hint(val name: String, val mapping: net.minecraft.client.KeyMapping, val active: Boolean = false)
        val hints = listOf(
            Hint("free_look", WingDroneKeyMappings.FREE_LOOK),
            Hint("thermal", WingDroneKeyMappings.THERMAL, WingDroneThermalClient.isOn()),
            Hint("auto_level", WingDroneKeyMappings.AUTO_LEVEL, WingDroneControlClient.autoLevelEnabled),
            Hint("autopilot", WingDroneKeyMappings.AUTOPILOT, WingDroneControlClient.autopilotEnabled)
        )
        var line = startY
        for (h in hints) {
            val text = Component.translatable("hud.superbwarfare.wing_drone.keys.${h.name}")
                .append(Component.literal(": "))
                .append(Component.literal(h.mapping.translatedKeyMessage.string))
            g.drawString(font, text, 12, line, if (h.active) on else -1, false)
            line += 10
        }
    }

    private fun RenderContext.renderOnRail(launcher: com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity) {
        renderFpvFrame()
        renderAttitudeOnRail(launcher)
        val font = mc.font
        val white = 0xFFE8F0F2.toInt()
        val cyan = 0xFF72D7E8.toInt()
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.title"), 12, 12, cyan, false)
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.on_rail"), 12, 26, white, false)
        val engine = if (launcher.isEngineRunning()) "hud.superbwarfare.wing_drone.rail_engine_on" else "hud.superbwarfare.wing_drone.rail_engine_off"
        guiGraphics.drawString(font, Component.translatable(engine), 12, 38, white, false)
        val railFuel = launcher.getFuelFraction()
        if (railFuel >= 0f) {
            guiGraphics.drawString(
                font, Component.translatable("hud.superbwarfare.wing_drone.fuel", Math.round(railFuel * 100f)),
                12, 50, if (railFuel < 0.2f) 0xFFFF5555.toInt() else white, false
            )
        }
        if (launcher.getRailPower() >= com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity.TAKEOFF_POWER) {
            guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.press_launch", WingDroneKeyMappings.LAUNCH.translatedKeyMessage.string), 12, 62, cyan, false)
        }
        // Мощность двигателя: то же место, что и в полёте (место «ПТР» у FPV). Взлёт по пробелу, когда мощность
        // не ниже порога (Ctrl добавляет, Shift убавляет).
        val railRpm = Math.round(launcher.getPropellerSpeedFraction(0f) * 100f)
        val railTarget = if (launcher.isEngineRunning())
            Math.round(com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity.propellerSpeedFactor(launcher.getRailPower()) * 100f) else 0
        val railRpmState = when {
            launcher.isEngineRunning() && railRpm < railTarget - 3 -> "rpm_spool_up"
            !launcher.isEngineRunning() && railRpm > 1 -> "rpm_spool_down"
            else -> null
        }
        renderPowerGauge(
            launcher.getRailPower(), com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity.TAKEOFF_POWER,
            railRpm, railTarget, railRpmState
        )
    }

    // Цели для рамок считаются раз в тик: поиск с проверкой видимости (noClip) дорогой, а в кадре меняются только позиции.
    private var targetsTick = Int.MIN_VALUE
    private var targetsDroneId = -1
    private var targetsCache: List<Entity> = emptyList()

    /**
     * Живые цели вокруг направления КАМЕРЫ (подвеса), а не носа корпуса. Раньше конус 30 градусов шёл от курса аппарата,
     * поэтому при повёрнутом подвесе рамок на целях в кадре не было. Конус сужается вместе с оптическим зумом.
     */
    private fun visibleTargets(wingDrone: WingDroneEntity): List<Entity> {
        if (targetsTick == wingDrone.tickCount && targetsDroneId == wingDrone.id) return targetsCache
        val camera = mc.gameRenderer.mainCamera
        val look = Vec3(camera.lookVector)
        val cone = (65.0 / WingDroneZoomHandler.getZoom().coerceAtLeast(1.0)).coerceIn(12.0, 65.0)
        targetsCache = SeekTool.seekQuery(wingDrone) {
            withinRange(256.0)
            withinAngle(camera.position, look, cone)
            baseFilter()
            smokeFilter()
            noVehicle()
            notFriendly()
            noClip()
        }.build()
        targetsTick = wingDrone.tickCount
        targetsDroneId = wingDrone.id
        return targetsCache
    }

    /** Рамки на живых целях в кадре, как у FPV. Позиции интерполируются по partialTick, чтобы рамка не дёргалась раз в тик. */
    private fun RenderContext.renderTargetMarkers(wingDrone: WingDroneEntity) {
        val pt = partialTick.toDouble()
        for (target in visibleTargets(wingDrone)) {
            val targetPos = Vec3(
                Mth.lerp(pt, target.xo, target.x),
                Mth.lerp(pt, target.yo, target.y) + target.eyeHeight,
                Mth.lerp(pt, target.zo, target.z)
            )
            val screenPos = targetPos.worldToScreen()
            if (screenPos.z > 0.0 && screenPos.x in 4.0..(screenWidth - 4.0)
                && screenPos.y in 4.0..(screenHeight - 4.0)
            ) {
                // Только рамка: расстояние до цели рядом с ней не пишется
                RenderHelper.blit(
                    guiGraphics.pose(), FRAME, screenPos.x.toFloat() - 12f, screenPos.y.toFloat() - 12f,
                    0f, 0f, 24f, 24f, 24f, 24f, 1f
                )
            }
        }
    }

    /**
     * Метки как у FPV (DroneHudOverlay): цель из «Параметров стрельбы» или указателя артиллерии во второй руке и позиции
     * своих орудий из указателя. Метки, ушедшие за край кадра, прижимаются к краю экрана. Только от первого лица и заднего третьего.
     */
    private fun RenderContext.renderFiringMarkers() {
        val camType = mc.options.cameraType
        if (camType != CameraType.FIRST_PERSON && camType != CameraType.THIRD_PERSON_BACK) return
        val offStack = player.offhandItem
        val isIndicator = offStack.item === ModItems.ARTILLERY_INDICATOR.get()
        if (!isIndicator && offStack.item !== ModItems.FIRING_PARAMETERS.get()) return

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.blendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
        )
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)

        // Точка, заданная для стрельбы
        val blockPos = offStack.firingParameters.pos
        val target = Vec3(blockPos.x.toDouble(), blockPos.y.toDouble(), blockPos.z.toDouble())
        if (target.canBeSeen()) drawEdgeClampedMarker(INDICATOR, target)

        // Позиции своих орудий из указателя артиллерии
        if (isIndicator) {
            val tags = offStack.getOrCreateTag().getList(ArtilleryIndicatorItem.TAG_CANNON, Tag.TAG_COMPOUND.toInt())
            for (m in tags.indices) {
                val cannon = EntityFindUtil.findEntity(player.level(), tags.getCompound(m).getString("UUID")) ?: continue
                if (cannon.position().canBeSeen()) {
                    drawEdgeClampedMarker(FRIENDLY_ARTILLERY, lerpGetEntityBoundingBoxCenter(cannon, partialTick))
                }
            }
        }

        RenderSystem.depthMask(true)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableDepthTest()
        RenderSystem.disableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
    }

    private fun RenderContext.drawEdgeClampedMarker(texture: net.minecraft.resources.ResourceLocation, worldPos: Vec3) {
        val point = worldPos.worldToScreen()
        RenderHelper.preciseBlit(
            guiGraphics, texture,
            Mth.clamp(point.x.toFloat() - 6f, 0f, (screenWidth - 12).toFloat()),
            Mth.clamp(point.y.toFloat() - 6f, 0f, (screenHeight - 12).toFloat()),
            0f, 0f, 12f, 12f, 12f, 12f
        )
    }

    override fun shouldRender(): Boolean = super.shouldRender() && (currentWingDrone() != null || currentLauncher() != null)

    override fun RenderContext.render() {
        val wingDrone = currentWingDrone()
        if (wingDrone == null) {
            currentLauncher()?.let { renderOnRail(it) }
            return
        }
        // Сначала рисуется весь HUD, затем готовый кадр (мир вместе с HUD и рамкой монитора) искажается помехами целиком, поэтому
        // HUD плывёт, расслаивается и рвётся так же, как картинка мира. Помехи нарастают с каждым блоком: за INTERFERENCE_RAMP_BLOCKS
        // до предела дальности (или потолка высоты) они только появляются и линейно усиливаются до максимума у самого предела.
        // Связь пропала и идёт отсчёт до потери (SIGNAL_STATE > 0: вне дальности, выше потолка, нет монитора): максимум.
        // После окончательной потери (SIGNAL_STATE < 0) помехи тоже идут на полную силу: они сопровождают падение до удара.
        // Повреждённая камера портит картинку под приборами
        WingDroneCameraDamage.draw(guiGraphics, screenWidth, screenHeight, wingDrone, partialTick)
        renderMain(wingDrone)
        val strength = maxOf(interferenceStrength(wingDrone), antennaStatic(wingDrone)) * WingDroneClientConfig.INTERFERENCE_INTENSITY.get().toFloat()
        if (strength > 0.005f) WingDroneSignalGlitch.draw(guiGraphics, screenWidth, screenHeight, strength.coerceIn(0f, 1f))
    }

    /**
     * Качество связи 0..1 = сколько запаса осталось: 1 у оператора и под потолком, 0 на пределе дальности или высоты
     * и после потери связи. Берётся худшее из запаса по дальности (от всей дальности управления) и запаса по высоте.
     * Повреждённая антенна не даёт связи лучше половины.
     */
    private fun signalQuality(wingDrone: WingDroneEntity): Float {
        if (wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE) != 0) return 0f
        val player = mc.player ?: return 0f
        var q = 1.0
        val controlRange = wingDrone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        if (controlRange > 0.0) {
            val left = controlRange - Math.hypot(player.x - wingDrone.x, player.z - wingDrone.z)
            q = minOf(q, left / controlRange)
        }
        val ceiling = wingDrone.entityData.get(WingDroneEntity.MAX_ALTITUDE)
        if (ceiling > 0) {
            q = minOf(q, (ceiling - wingDrone.y) / SIGNAL_ALTITUDE_ZONE)
        }
        if (wingDrone.isAntennaDamaged()) q = minOf(q, 0.5)
        return q.coerceIn(0.0, 1.0).toFloat()
    }

    /** Индикатор связи слева сверху: 4 полоски, зелёные (4-3), жёлтая зона (2), красные (1 и потеря связи). */
    private fun RenderContext.renderSignalBars(wingDrone: WingDroneEntity) {
        if (wingDrone.isCrashing() && wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE) == 0) return
        val q = signalQuality(wingDrone)
        val bars = when {
            q > 0.75f -> 4
            q > 0.50f -> 3
            q > 0.25f -> 2
            q > 0f -> 1
            else -> 0
        }
        val color = when {
            bars >= 3 -> 0xFF55FF55.toInt()
            bars == 2 -> 0xFFFFD83A.toInt()
            else -> 0xFFFF5555.toInt()
        }
        val lost = bars == 0
        val g = guiGraphics
        val baseX = 12
        val bottom = 12 + SIGNAL_BARS_HEIGHT
        val dim = 0x66808080
        for (i in 0 until 4) {
            val h = 3 + i * 2
            val x = baseX + i * 4
            // При полной потере все полоски красные и мигают; остальное время горят первые `bars` штук, остальные тусклые
            val c = if (lost) (if (WingDroneWarningClient.blinkOn()) color else dim)
            else if (i < bars) color else dim
            g.fill(x, bottom - h, x + 3, bottom, c)
        }
    }

    /** Сила помех 0..1: 0 вне зоны предупреждения, 1 у предела связи, во время отсчёта потери и при падении после неё. */
    private fun interferenceStrength(wingDrone: WingDroneEntity): Float {
        val state = wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE)
        if (state != 0) return 1f
        val player = mc.player ?: return 0f
        var k = 0.0
        val controlRange = wingDrone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        if (controlRange > 0.0) {
            val left = controlRange - Math.hypot(player.x - wingDrone.x, player.z - wingDrone.z)
            k = maxOf(k, (INTERFERENCE_RAMP_BLOCKS - left) / INTERFERENCE_RAMP_BLOCKS)
        }
        val ceiling = wingDrone.entityData.get(WingDroneEntity.MAX_ALTITUDE)
        if (ceiling > 0) {
            val left = ceiling - wingDrone.y
            k = maxOf(k, (INTERFERENCE_RAMP_BLOCKS - left) / INTERFERENCE_RAMP_BLOCKS)
        }
        // Линейно: каждый блок ближе к пределу добавляет одну и ту же долю (1/INTERFERENCE_RAMP_BLOCKS) силы
        return k.coerceIn(0.0, 1.0).toFloat()
    }

    /** Помехи повреждённой антенны: постоянная слабая рябь строк и неровные по времени сильные срывы картинки. */
    private fun RenderContext.antennaStatic(wingDrone: WingDroneEntity): Float {
        if (!wingDrone.isAntennaDamaged()) return 0f
        val t = (wingDrone.tickCount + partialTick).toDouble()
        // Произведение двух волн с разными периодами: срывы приходят неравномерно и разной силы
        val burst = (kotlin.math.sin(t * 0.11) * kotlin.math.sin(t * 0.047 + 1.3) - 0.45).coerceAtLeast(0.0) / 0.55
        return (0.22 + 0.65 * burst).toFloat()
    }

    private fun RenderContext.renderMain(wingDrone: WingDroneEntity) {
        val noVideo = WingDroneCameraDamage.isBlack(wingDrone)
        // При виде спереди рамка монитора заменена значком оператора: без картинки его не показываем
        if (!noVideo || mc.options.cameraType != CameraType.THIRD_PERSON_FRONT) renderFpvFrame()
        renderAttitude(wingDrone)
        renderSignalBars(wingDrone)
        renderKeyHints(SIGNAL_BARS_BLOCK_BOTTOM + 6)
        val graphics = guiGraphics
        val font = mc.font
        // Под подсказками клавиш: отказы, не влияющие на полёт
        // Температура двигателя: справа от центра, на строке «ВЫРАВНИВАНИЕ» (напротив неё), правее её текста и под шкалой зума.
        // Видна всегда (пока аппарат не падает): белая до 40%, оранжевая с 40%, красная с 80%; баннер перегрева рисуется в центре, на строке повреждений (ниже)
        val heat = wingDrone.getEngineHeat()
        val overheat = wingDrone.isOverheated()
        if (!wingDrone.isCrashing()) {
            val line = Component.translatable("hud.superbwarfare.wing_drone.engine_temp", wingDrone.getEngineTemp())
            val color = if (overheat || heat >= 80) 0xFFFF5555.toInt() else if (heat >= 40) 0xFFAA00 else -1
            val tempX = (screenWidth / 2 + LADDER_HALF.toInt() + GAUGE_GAP.toInt())
                .coerceAtMost(screenWidth - font.width(line) - 8) - 10
            graphics.drawString(font, line, tempX, screenHeight / 2 + 33 + 45 + HUD_TEXT_SHIFT_Y, color, false)
        }
        if (wingDrone.isAntennaDamaged() && !wingDrone.isCrashing()) {
            graphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.antenna_damaged"), 12, 56 + SIGNAL_BARS_SHIFT, 0xFF6B00, false)
        }
        if (wingDrone.isCameraDamaged() && !wingDrone.isCrashing()) {
            val key = if (wingDrone.isCameraDead()) "no_video" else "camera_damaged"
            graphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.$key"), 12, 66 + SIGNAL_BARS_SHIFT, if (wingDrone.isCameraDead()) 0xFFFF5555.toInt() else 0xFF6B00, false)
        }
        // Раскладка как у FPV Drone (DroneHudOverlay): левая колонка начинается там же, где у FPV «ЗДР» (центр - 77, центр + 33),
        // строки идут вниз с шагом 9 px; МОЩНОСТЬ стоит там же, где у FPV «ПТР» (центр + 12, центр - 37).
        val x = screenWidth / 2 - 77
        // Нижний левый блок (ДИСТ, ДАЛЬН, НАД ЗЕМЛЁЙ, ТОПЛИВО, ВЫРАВНИВАНИЕ, УДЕРЖАНИЕ) сдвинут вниз на HUD_TEXT_SHIFT_Y; текст левого верхнего угла не затронут
        val y = screenHeight / 2 + 33 + HUD_TEXT_SHIFT_Y
        val white = -1
        val warning = 0xFFFF5555.toInt()

        // Дальность считается по направлению КАМЕРЫ (подвеса), как у FPV по взгляду его камеры. Раньше луч и конус шли по носу
        // корпуса, и при повёрнутом подвесе строка показывала дальность не до той точки, на которую наведён прицел.
        // Начало луча остаётся у аппарата, чтобы при внешнем виде в дальность не входили 4 блока от камеры до самолёта.
        val camera = mc.gameRenderer.mainCamera
        val look = Vec3(camera.lookVector).normalize()
        val start = wingDrone.position().add(0.0, 0.35, 0.0)
        val end = start.add(look.scale(512.0))
        val hit = wingDrone.level().clip(
            ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, wingDrone)
        )
        val blockRange = if (hit.type == net.minecraft.world.phys.HitResult.Type.MISS) {
            512.0
        } else start.distanceTo(hit.location)
        val lookingEntity = if (noVideo) null else SeekTool.seekQuery(wingDrone) {
            withinRange(512.0)
            withinAngle(camera.position, look, 2.0 / WingDroneZoomHandler.getZoom().coerceAtLeast(1.0))
            baseFilter()
            smokeFilter()
            noVehicle()
            notFriendly()
            isNotOwner()
            noClip()
        }.buildWithClosest()
        val objectRange = lookingEntity?.let { wingDrone.distanceTo(it).toDouble() } ?: blockRange

        // Потеря сигнала как у FPV Drone (DroneHudOverlay): красная надпись «ПОТЕРЯ СИГНАЛА» над прицелом, когда до предела
        // дальности остаётся меньше 48 блоков, и красные «ДАЛЬН»/«ДИСТ». Предел берётся с сервера (CONTROL_RANGE), метрика
        // та же, что на сервере (расстояние по прямой в горизонтали).
        val state = wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE)
        val operatorDistance = player.position().subtract(wingDrone.position()).horizontalDistance()
        val controlRange = wingDrone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        val serverDistance = Math.hypot(player.x - wingDrone.x, player.z - wingDrone.z)
        val ceiling = wingDrone.entityData.get(WingDroneEntity.MAX_ALTITUDE)
        val altitudeWarning = ceiling > 0 && wingDrone.y > ceiling - WingDroneEntity.ALTITUDE_WARNING_MARGIN
        val signalWarning = state != 0 || altitudeWarning || (controlRange > 0.0 && serverDistance > controlRange - 48)
        val infoColor = if (signalWarning) -65536 else white
        if (signalWarning) {
            // Центрируем по ширине строки: фиксированное смещение -18 (как у FPV) уводило надпись вправо от центра прицела
            val lostLabel = Component.translatable("tips.superbwarfare.drone.warning")
            graphics.drawString(
                font, lostLabel,
                screenWidth / 2 - font.width(lostLabel) / 2, screenHeight / 2 - 47, -65536, false
            )
        }

        // ВЫС и СКОР убраны: высота и скорость уже есть в центральном блоке (renderAttitude: «73m», «51km/h»)
        val engineStalled = wingDrone.getEngineState() != WingDroneEntity.ENGINE_RUNNING
        val flightRpm = wingDrone.getRpmPercent()
        val flightRpmTarget = wingDrone.getRpmTargetPercent()
        val flightEngineState = wingDrone.getEngineState()
        val flightRpmState = when {
            wingDrone.isCrashing() -> null
            flightEngineState == WingDroneEntity.ENGINE_RESTARTING -> "rpm_restart"
            flightEngineState == WingDroneEntity.ENGINE_STALLED && flightRpm > 1 -> "rpm_spool_down"
            flightEngineState == WingDroneEntity.ENGINE_RUNNING && !wingDrone.isEngineChoking() && flightRpm < flightRpmTarget - 4 -> "rpm_spool_up"
            else -> null
        }
        renderPowerGauge(wingDrone.entityData.get(WingDroneEntity.ENGINE_POWER), null, flightRpm, flightRpmTarget, flightRpmState)
        if (engineStalled) {
            graphics.drawString(
                font, Component.translatable("hud.superbwarfare.wing_drone.engine_stalled"),
                screenWidth / 2 + 12, screenHeight / 2 - 37, warning, false
            )
        }
        // ОТ СТАРТА убрана: расстояние до оператора (ДИСТ) показывает то же самое и одновременно служит для потери сигнала
        val rangeText = Component.translatable(
            "hud.superbwarfare.wing_drone.range",
            if (noVideo || objectRange >= 512.0) "---" else format1D(objectRange)
        )
        lookingEntity?.let { rangeText.append("  ").append(it.displayName) }
        // ДАЛЬН (до цели под прицелом) стоит у центра справа от первой строки левой колонки, ДИСТ (до оператора) - первая строка колонки
        graphics.drawString(font, rangeText, screenWidth / 2 + 14, y, infoColor, false)
        graphics.drawString(
            font,
            Component.translatable("tips.superbwarfare.drone.distance").append(Component.literal(format1D(operatorDistance, "m"))),
            x, y, infoColor, false
        )

        // Топливо: красным ниже 20%, мигает ниже 10%; при выключенном в конфиге топливе (-1) строка не рисуется
        val fuelPercent = wingDrone.getEnergyPercent()
        if (fuelPercent >= 0) {
            val lowFuel = fuelPercent <= 20
            if (!(fuelPercent <= 10 && !WingDroneWarningClient.blinkOn())) {
                graphics.drawString(
                    font, Component.translatable("hud.superbwarfare.wing_drone.fuel", fuelPercent),
                    x, y + 18, if (lowFuel) warning else white, false
                )
            }
        }

        // Режим камеры: THERMAL при включённом тепловизоре, под строкой AGL / топлива
        if (WingDroneThermalClient.isOn()) {
            graphics.drawString(
                font, Component.translatable("hud.superbwarfare.wing_drone.thermal", WingDroneKeyMappings.THERMAL.translatedKeyMessage.string),
                x, y + 27, white, false
            )
        }

        // Авто-выравнивание носа: ВКЛ/ВЫКЛ и клавиша переключения (берётся из настроек управления, поэтому подсказка верна и после переназначения)
        if (!wingDrone.isCrashing()) {
            val levelOn = WingDroneControlClient.autoLevelEnabled
            val keyName = WingDroneKeyMappings.AUTO_LEVEL.translatedKeyMessage.string
            graphics.drawString(
                font,
                Component.translatable(
                    if (levelOn) "hud.superbwarfare.wing_drone.auto_level_on" else "hud.superbwarfare.wing_drone.auto_level_off", keyName
                ),
                x, y + 45, if (levelOn) 0x55FF55 else 0xFF6B00, false
            )
        }

        // Автопилот: ВКЛ с запомненными высотой и курсом (оранжево-зелёным, как индикатор выравнивания) или ВЫКЛ с подсказкой клавиши
        if (!wingDrone.isCrashing()) {
            val autopilotOn = WingDroneControlClient.autopilotEnabled
            if (autopilotOn && !autopilotWasOn) {
                autopilotAltitude = wingDrone.y
                autopilotHeading = (((wingDrone.getYaw(partialTick) + 180f) % 360f) + 360f) % 360f
            }
            autopilotWasOn = autopilotOn
            val keyName = WingDroneKeyMappings.AUTOPILOT.translatedKeyMessage.string
            val line = if (autopilotOn) {
                Component.translatable(
                    "hud.superbwarfare.wing_drone.autopilot_on", keyName,
                    format0DSafe(autopilotAltitude), String.format("%03d", Math.round(autopilotHeading) % 360)
                )
            } else {
                Component.translatable("hud.superbwarfare.wing_drone.autopilot_off", keyName)
            }
            graphics.drawString(font, line, x, y + 54, if (autopilotOn) 0x55FF55 else white, false)
        } else {
            autopilotWasOn = false
        }

        val ground = WingDroneWarningClient.heightAboveGround
        graphics.drawString(
            font,
            Component.translatable("hud.superbwarfare.wing_drone.above_ground", if (ground < 0.0) "---" else format1D(ground)),
            x, y + 9, if (WingDroneWarningClient.lowAltitude) warning else white, false
        )

        if (!noVideo) {
            renderTargetMarkers(wingDrone)
            renderFiringMarkers()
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
        // Повреждение: «ДВИГАТЕЛЬ ПОВРЕЖДЁН» оранжевым, «ПОДБИТ» красным (мигает); строка над предупреждением об энергии
        // Низкая мощность (ниже порога, см. updateLowPower): мигающая красная надпись на той же строке; приоритетнее «подбит»/«повреждён»
        val lowPowerState = wingDrone.getLowPowerState()
        if (lowPowerState > 0 && !wingDrone.isElevonDamaged() && !(lowPowerState == 2 && wingDrone.isEngineDamaged())) {
            if (WingDroneWarningClient.blinkOn()) {
                val label = Component.translatable("hud.superbwarfare.wing_drone.low_power")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 79, -65536, false)
            }
        } else if (wingDrone.isShotUp() || wingDrone.isEngineDamaged()) {
            val shotUp = wingDrone.isShotUp()
            if (!shotUp || WingDroneWarningClient.blinkOn()) {
                val label = Component.translatable(if (wingDrone.isElevonDamaged()) "hud.superbwarfare.wing_drone.elevons_damaged" else if (shotUp) "hud.superbwarfare.wing_drone.shot_up" else "hud.superbwarfare.wing_drone.engine_damaged")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 79, if (shotUp) -65536 else 0xFF6B00, false)
            }
        }
        // Строка повреждений по центру: повреждённое крыло (оранжевым, постоянно) и «ПЕРЕГРЕВ ДВИГАТЕЛЯ» (красным, мигает).
        // Если горят обе надписи, они стоят рядом на одной строке (пара по центру) и не накладываются. Раскладка зависит только
        // от состояния, а не от мигания, поэтому крыло не прыгает, когда перегрев гаснет на такте мигания.
        val wingShown = wingDrone.areControlsDamaged() && !wingDrone.isShotUp() && !wingDrone.isCrashing()
        val overheatShown = overheat && !wingDrone.isCrashing()
        if (wingShown || overheatShown) {
            // На 5 px ниже прежнего, чтобы не касаться подписи курса компаса
            val controlsY = centerY - 94
            val wingLabel = if (wingShown) {
                val wing = when {
                    wingDrone.isLeftWingDamaged() && wingDrone.isRightWingDamaged() -> "both_wings_damaged"
                    wingDrone.isLeftWingDamaged() -> "left_wing_damaged"
                    else -> "right_wing_damaged"
                }
                Component.translatable("hud.superbwarfare.wing_drone.$wing")
            } else null
            val overheatLabel = if (overheatShown) Component.translatable("hud.superbwarfare.wing_drone.overheat") else null
            val gap = 12
            val wingW = wingLabel?.let { font.width(it) } ?: 0
            val overheatW = overheatLabel?.let { font.width(it) } ?: 0
            val totalW = wingW + overheatW + if (wingLabel != null && overheatLabel != null) gap else 0
            var cursor = centerX - totalW / 2
            if (wingLabel != null) {
                graphics.drawString(font, wingLabel, cursor, controlsY, 0xFF6B00, false)
                cursor += wingW + gap
            }
            if (overheatLabel != null && WingDroneWarningClient.blinkOn()) {
                graphics.drawString(font, overheatLabel, cursor, controlsY, 0xFFFF5555.toInt(), false)
            }
        }
        // Предупреждения по энергии с теми же порогами и цветами, что в HUD A-10 (LOW POWER ниже 20%, NO POWER! ниже 2%)
        if (wingDrone.hasEnergyStorage()) {
            val energy = wingDrone.energy
            val maxEnergy = wingDrone.maxEnergy
            if (energy < 0.02 * maxEnergy) {
                val label = Component.translatable("hud.superbwarfare.wing_drone.no_fuel")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 69, -65536, false)
            } else if (energy < 0.2 * maxEnergy) {
                val label = Component.translatable("hud.superbwarfare.wing_drone.low_fuel")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 69, 0xFF6B00, false)
            }
        }
    }
}

/** За сколько блоков до предела связи (дальности или потолка высоты) начинают нарастать помехи. */
private const val INTERFERENCE_RAMP_BLOCKS = 20.0
