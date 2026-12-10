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
import com.mojang.blaze3d.platform.NativeImage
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
        val font = mc.font
        val white = 0xFFE8F0F2.toInt()
        val cyan = 0xFF72D7E8.toInt()
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.title"), 12, 12, cyan, false)
        guiGraphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.on_rail"), 12, 26, white, false)
        val engine = if (launcher.isEngineRunning()) "hud.superbwarfare.wing_drone.rail_engine_on" else "hud.superbwarfare.wing_drone.rail_engine_off"
        guiGraphics.drawString(font, Component.translatable(engine), 12, 38, white, false)
        guiGraphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.zoom", format1D(WingDroneZoomHandler.getZoom())),
            12, 50, white, false
        )
        guiGraphics.drawString(font, Component.literal("+"), screenWidth / 2 - 2, screenHeight / 2 - 4, cyan, false)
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
        val graphics = guiGraphics
        val font = mc.font
        val x = 12
        val y = 12
        val white = 0xFFE8F0F2.toInt()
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
        val lookingEntity = SeekTool.seekLivingEntity(wingDrone, 512.0, 4.0)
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

        graphics.drawString(font, Component.translatable("hud.superbwarfare.wing_drone.title"), x, y, cyan, false)
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.alt", format1D(wingDrone.y)),
            x, y + 14, white, false
        )
        graphics.drawString(
            font,
            Component.translatable("hud.superbwarfare.wing_drone.speed", format1D(wingDrone.deltaMovement.length() * 20.0)),
            x, y + 26, white, false
        )
        val engineStalled = wingDrone.getEngineState() != WingDroneEntity.ENGINE_RUNNING
        val powerText = if (engineStalled) {
            Component.translatable("hud.superbwarfare.wing_drone.engine_stalled")
        } else {
            Component.translatable("hud.superbwarfare.wing_drone.power", wingDrone.entityData.get(WingDroneEntity.ENGINE_POWER))
        }
        graphics.drawString(font, powerText, x, y + 98, if (engineStalled) warning else white, false)
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.from_launch", format1D(wingDrone.getFlightDistance())),
            x, y + 38, white, false
        )
        val rangeText = Component.translatable(
            "hud.superbwarfare.wing_drone.range",
            if (objectRange >= 512.0) "---" else format1D(objectRange)
        )
        lookingEntity?.let { rangeText.append("  ").append(it.displayName) }
        graphics.drawString(font, rangeText, x, y + 50, infoColor, false)
        graphics.drawString(font, linkText, x, y + 62, if (linkWarning) warning else cyan, false)
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.zoom", format1D(WingDroneZoomHandler.getZoom())),
            x, y + 74, white, false
        )
        graphics.drawString(
            font,
            Component.translatable("tips.superbwarfare.drone.distance").append(Component.literal(format1D(operatorDistance, "m"))),
            x, y + 86, infoColor, false
        )

        val ground = WingDroneWarningClient.heightAboveGround
        graphics.drawString(
            font,
            Component.translatable("hud.superbwarfare.wing_drone.above_ground", if (ground < 0.0) "---" else format1D(ground)),
            x, y + 110, if (WingDroneWarningClient.lowAltitude) warning else white, false
        )
        graphics.drawString(
            font, Component.translatable("hud.superbwarfare.wing_drone.signal", WingDroneWarningClient.signalPercent),
            x, y + 122, if (farFromOperator) warning else white, false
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
                graphics.drawString(font, Component.literal("◇"), markerX - 3, markerY - 5, warning, false)
                graphics.drawString(
                    font,
                    Component.literal("${format1D(wingDrone.distanceTo(target).toDouble())}m"),
                    markerX + 6, markerY - 4, white, false
                )
            }
        }

        val centerX = screenWidth / 2
        val centerY = screenHeight / 2
        graphics.drawString(font, Component.literal("+"), centerX - 2, centerY - 4, cyan, false)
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
