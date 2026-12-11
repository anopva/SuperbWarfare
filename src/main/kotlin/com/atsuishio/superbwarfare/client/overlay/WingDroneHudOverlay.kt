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
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

@OnlyIn(Dist.CLIENT)
object WingDroneHudOverlay : CommonOverlay("wing_drone_hud") {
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
        guiGraphics.blit(DRONE_FOV, screenWidth / 2 + 100, screenHeight / 2 - 64, 0f, 0f, 64, 129, 64, 129)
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
        val addW = (screenWidth / screenHeight) * 48
        val addH = (screenWidth / screenHeight) * 27
        RenderHelper.preciseBlit(
            guiGraphics, DRONE_FOV_MOVE, screenWidth.toFloat() / 2 + 100,
            (screenHeight / 2f - 64 - ((zoom - 1) * 23.8)).toFloat(), 0f, 0f, 64f, 129f, 64f, 129f
        )
        guiGraphics.drawString(
            mc.font, Component.literal(format1D(zoom, "x")),
            screenWidth / 2 + 144, screenHeight / 2 + 56 - ((zoom - 1) * 23.8).toInt(), -1, false
        )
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

    private const val NOISE_W = 128
    private const val NOISE_H = 72
    private val NOISE_ID = loc("wing_drone_signal_noise")
    private var noiseTexture: DynamicTexture? = null
    private val noiseRandom = java.util.Random()
    private var lastNoiseMillis = 0L

    /** Текстура шума создаётся один раз и перерисовывается примерно 25 раз в секунду. */
    private fun RenderContext.updateNoise(): DynamicTexture? {
        var tex = noiseTexture
        if (tex == null) {
            tex = DynamicTexture(NativeImage(NativeImage.Format.RGBA, NOISE_W, NOISE_H, false))
            mc.textureManager.register(NOISE_ID, tex)
            noiseTexture = tex
        }
        val image = tex.pixels ?: return null
        val now = System.currentTimeMillis()
        if (now - lastNoiseMillis >= 40) {
            lastNoiseMillis = now
            for (y in 0 until NOISE_H) {
                // Редкие строки сдвинуты по яркости: похоже на помехи аналоговой картинки
                val bright = if (noiseRandom.nextInt(18) == 0) 70 else 0
                for (x in 0 until NOISE_W) {
                    val g = (noiseRandom.nextInt(200) + bright).coerceAtMost(255)
                    image.setPixelRGBA(x, y, (0xFF shl 24) or (g shl 16) or (g shl 8) or g)
                }
            }
            tex.upload()
        }
        return tex
    }

    /** Связь потеряна: на весь экран шум и надпись, затем (через несколько секунд) монитор сам отключится. */
    private fun RenderContext.renderSignalLost() {
        val tex = updateNoise()
        if (tex != null) {
            guiGraphics.blit(NOISE_ID, 0, 0, screenWidth, screenHeight, 0f, 0f, NOISE_W, NOISE_H, NOISE_W, NOISE_H)
        } else {
            guiGraphics.fill(0, 0, screenWidth, screenHeight, 0xFF303030.toInt())
        }
        val font = mc.font
        val label = Component.translatable("hud.superbwarfare.wing_drone.signal_lost_big")
        val scale = 3f
        val textW = font.width(label)
        val cx = screenWidth / 2
        val cy = screenHeight / 2
        guiGraphics.fill(cx - (textW * scale / 2).toInt() - 10, cy - 18, cx + (textW * scale / 2).toInt() + 10, cy + 18, 0xB0000000.toInt())
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(cx.toFloat(), cy.toFloat(), 0f)
        pose.scale(scale, scale, 1f)
        guiGraphics.drawString(font, label, -textW / 2, -4, 0xFFFF5555.toInt(), false)
        pose.popPose()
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
        val power = launcher.getRailPower()
        guiGraphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.power", power),
            screenWidth / 2 + 12, screenHeight / 2 - 37, -1, false
        )
        guiGraphics.drawString(
            font,
            Component.translatable(
                "hud.superbwarfare.wing_drone.takeoff_power",
                com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity.TAKEOFF_POWER
            ),
            screenWidth / 2 + 12, screenHeight / 2 - 28, 0xFF909090.toInt(), false
        )
    }

    override fun shouldRender(): Boolean = super.shouldRender() && (currentWingDrone() != null || currentLauncher() != null)

    override fun RenderContext.render() {
        val wingDrone = currentWingDrone()
        if (wingDrone == null) {
            currentLauncher()?.let { renderOnRail(it) }
            return
        }
        if (wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE) < 0) {
            renderSignalLost()
            return
        }
        renderFpvFrame()
        val graphics = guiGraphics
        val font = mc.font
        // Раскладка как у FPV Drone (DroneHudOverlay): левая колонка начинается там же, где у FPV «ЗДР» (центр - 77, центр + 33),
        // строки идут вниз с шагом 9 px; МОЩНОСТЬ стоит там же, где у FPV «ПТР» (центр + 12, центр - 37).
        val x = screenWidth / 2 - 77
        val y = screenHeight / 2 + 33
        val white = -1
        val cyan = 0xFF72D7E8.toInt()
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

        val state = wingDrone.entityData.get(WingDroneEntity.SIGNAL_STATE)
        // Расстояние по горизонтали, как у обычного дрона. «Слабый сигнал» считает WingDroneWarningClient:
        // с weak_signal_range_percent клиентского конфига (предел дальности берётся с сервера, см. WingDroneEntity.controlRange).
        val operatorDistance = player.position().subtract(wingDrone.position()).horizontalDistance()
        val farFromOperator = WingDroneWarningClient.weakSignal
        val infoColor = if (farFromOperator) -65536 else white
        val linkWarning = farFromOperator || state != 0
        val linkText = when {
            state < 0 -> Component.translatable("hud.superbwarfare.wing_drone.link_lost")
            state > 0 -> Component.translatable("hud.superbwarfare.wing_drone.link_lost_in", (state + 18) / 20)
            farFromOperator -> Component.translatable("hud.superbwarfare.wing_drone.link_weak")
            else -> Component.translatable("hud.superbwarfare.wing_drone.link_connected")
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
        val powerText = if (engineStalled) {
            Component.translatable("hud.superbwarfare.wing_drone.engine_stalled")
        } else {
            Component.translatable("hud.superbwarfare.wing_drone.power", wingDrone.entityData.get(WingDroneEntity.ENGINE_POWER))
        }
        graphics.drawString(font, powerText, screenWidth / 2 + 12, screenHeight / 2 - 37, if (engineStalled) warning else white, false)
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
        graphics.drawString(font, linkText, x, y + 36, if (linkWarning) warning else cyan, false)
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
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.signal", WingDroneWarningClient.signalPercent),
            x, y + 45, if (farFromOperator) warning else white, false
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
                RenderHelper.blit(graphics.pose(), FRAME, markerX - 12f, markerY - 12f, 0f, 0f, 24f, 24f, 24f, 24f, 1f)
                graphics.drawString(
                    font,
                    Component.literal("${format1D(wingDrone.distanceTo(target).toDouble())}m"),
                    markerX + 6, markerY - 4, white, false
                )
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
            if (farFromOperator) {
                val label = Component.translatable("hud.superbwarfare.wing_drone.weak_signal")
                graphics.drawString(font, label, centerX - font.width(label) / 2, centerY - 47, warning, false)
            }
        }
        if (state < 0) {
            val label = Component.translatable("hud.superbwarfare.wing_drone.signal_lost_big")
            graphics.drawString(font, label, centerX - font.width(label) / 2, centerY + 22, warning, false)
        }
    }
}
