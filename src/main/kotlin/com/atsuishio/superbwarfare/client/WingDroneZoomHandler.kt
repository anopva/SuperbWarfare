package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/**
 * Оптический зум «Wing Drone» (1x-6x, колесо мыши, пока монитор включён), как у FPV-монитора.
 * Поля FOV FPV-дрона не трогает.
 *
 * Обработчик колеса стоит с наивысшим приоритетом: зум должен забрать прокрутку раньше остальных обработчиков мода
 * и других модов (иначе колесо уходило бы им, а зум оставался на 1x). FOV меняется после остальных обработчиков.
 * Класс написан на Kotlin и подписывается так же, как остальные клиентские объекты «Wing Drone».
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneZoomHandler {
    private const val MIN_ZOOM = 1.0
    private const val MAX_ZOOM = 6.0
    private const val SCROLL_STEP = 0.4

    /**
     * Постоянная времени сглаживания зума, секунды. Раньше стоял фиксированный lerp(0.22) на каждый кадр, из-за чего на 144 FPS
     * зум менялся в разы быстрее, чем на 30. 0.067 с даёт ту же скорость, что давал lerp(0.22) на 60 FPS: -dt / ln(1 - 0.22).
     */
    private const val ZOOM_TIME_CONSTANT = 0.067

    private var zoom = MIN_ZOOM
    private var zoomLerp = MIN_ZOOM
    private var lastFovNanos = 0L

    /** Новый аппарат начинает без зума: вызывает [WingDroneSessionClient], когда прежний аппарат пропал. */
    @JvmStatic
    fun reset() {
        zoom = MIN_ZOOM
        zoomLerp = MIN_ZOOM
    }

    /** Монитор в руке включён и подключён: и к летящему аппарату, и к лежащему на пусковой. */
    private fun isMonitorActive(): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onMouseScroll(event: InputEvent.MouseScrollingEvent) {
        if (!isMonitorActive()) return
        // В третьем лице Alt (клавиша свободного обзора) + колесо меняет дистанцию внешней камеры, остальное колесо - зум
        val cameraType = Minecraft.getInstance().options.cameraType
        if (cameraType != net.minecraft.client.CameraType.FIRST_PERSON
            && WingDroneKeyMappings.isHeld(WingDroneKeyMappings.FREE_LOOK)
        ) {
            WingDroneCameraClient.adjustThirdPersonDistance(event.scrollDelta)
        } else {
            zoom = Mth.clamp(zoom + event.scrollDelta * SCROLL_STEP, MIN_ZOOM, MAX_ZOOM)
        }
        event.isCanceled = true
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    fun onComputeFov(event: ViewportEvent.ComputeFov) {
        if (!isMonitorActive()) {
            zoomLerp = MIN_ZOOM
            lastFovNanos = 0L
            return
        }
        // Шаг по реальному времени кадра, а не по числу кадров; один вызов события = один кадр
        val now = System.nanoTime()
        if (net.minecraft.client.Minecraft.getInstance().isPaused) {
            lastFovNanos = now
            event.fov = event.fov / zoomLerp
            return
        }
        val dt = if (lastFovNanos == 0L) 0.0 else ((now - lastFovNanos) / 1_000_000_000.0).coerceIn(0.0, 0.1)
        lastFovNanos = now
        zoomLerp = Mth.lerp(1.0 - kotlin.math.exp(-dt / ZOOM_TIME_CONSTANT), zoomLerp, zoom)
        event.fov = event.fov / zoomLerp
    }

    /** Текущее (сглаженное) увеличение: его же показывает шкала на HUD и использует подвижная камера. */
    @JvmStatic
    fun getZoom(): Double = zoomLerp
}
