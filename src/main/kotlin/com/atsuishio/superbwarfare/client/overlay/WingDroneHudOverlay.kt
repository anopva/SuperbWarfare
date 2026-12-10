package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.WingDroneWarningClient
import com.atsuishio.superbwarfare.client.WingDroneZoomHandler
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.SeekTool
import com.atsuishio.superbwarfare.tools.worldToScreen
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

    override fun shouldRender(): Boolean = super.shouldRender() && currentWingDrone() != null

    override fun RenderContext.render() {
        val wingDrone = currentWingDrone() ?: return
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
