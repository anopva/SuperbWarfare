package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.overlay.components.CENTER
import com.atsuishio.superbwarfare.client.overlay.components.StringComponent
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.plus
import net.minecraft.network.chat.Component
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/** HUD пусковой «Wing Drone»: углы и наличие аппарата показываются, когда игрок смотрит на установку. */
@OnlyIn(Dist.CLIENT)
object WingDroneLauncherInfoOverlay : CommonOverlay("wing_drone_launcher_info") {
    val BASE_POINT = CENTER.offset(-90F, -26F)
    val PITCH = StringComponent(BASE_POINT)
    val YAW = StringComponent(BASE_POINT.offsetY(10F))
    val DRONE = StringComponent(BASE_POINT.offsetY(20F))
    val ENGINE = StringComponent(BASE_POINT.offsetY(30F))
    val MONITOR = StringComponent(BASE_POINT.offsetY(40F))
    val FUEL = StringComponent(BASE_POINT.offsetY(50F))

    init {
        registerComponents(PITCH, YAW, DRONE, ENGINE, MONITOR, FUEL)
    }

    /** Пока включён монитор Wing Drone (камера аппарата или направляющая на мониторе), свой HUD пусковой не нужен: всё есть в HUD полёта. */
    private fun monitorInUse(): Boolean {
        val player = com.atsuishio.superbwarfare.tools.localPlayer ?: return false
        val stack = player.mainHandItem
        if (stack.item !== com.atsuishio.superbwarfare.init.ModItems.WING_DRONE_MONITOR.get()) return false
        return stack.tag?.getBoolean(com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem.USING) == true
    }

    override fun shouldRender(): Boolean {
        return super.shouldRender() && !monitorInUse() && WingDroneLauncherEntity.fromTrace(OverlayTraceHandler.playerReachEntity) != null
    }

    override fun RenderContext.preRender() {
        val launcher = WingDroneLauncherEntity.fromTrace(OverlayTraceHandler.playerReachEntity) ?: return

        // Подписи берём у миномёта: «Наклон: » и «Угол: »
        PITCH.component =
            Component.translatable("tips.superbwarfare.mortar.pitch") +
                    format1D(launcher.getElevation(partialTick).toDouble(), "°")

        val yaw = ((launcher.getAimYaw(partialTick) % 360f) + 360f) % 360f
        YAW.component =
            Component.translatable("tips.superbwarfare.mortar.yaw") + format1D(yaw.toDouble(), "°")

        val state = if (launcher.hasDrone()) "loaded" else "empty"
        DRONE.component = Component.translatable("tips.superbwarfare.wing_drone_launcher.drone")
            .append(Component.translatable("tips.superbwarfare.wing_drone_launcher.drone.$state"))

        val engineState = when {
            launcher.isEngineIgnited() -> "on"
            launcher.isEngineStarting() -> "starting"
            else -> "off"
        }
        ENGINE.component = Component.translatable("tips.superbwarfare.wing_drone_launcher.engine")
            .append(Component.translatable("tips.superbwarfare.wing_drone_launcher.engine.$engineState"))

        val fuel = launcher.getFuelFraction()
        FUEL.component = if (fuel < 0f) Component.empty() else Component.translatable("tips.superbwarfare.wing_drone_launcher.fuel") +
                    format1D(fuel * 100.0, "%")

        val monitorState = if (launcher.isLinked()) "linked" else "none"
        MONITOR.component = Component.translatable("tips.superbwarfare.wing_drone_launcher.monitor")
            .append(Component.translatable("tips.superbwarfare.wing_drone_launcher.monitor.$monitorState"))
    }
}
