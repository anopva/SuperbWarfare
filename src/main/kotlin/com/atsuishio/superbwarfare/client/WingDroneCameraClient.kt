package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.message.send.WingDroneCameraMessage
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Камера Wing Drone. Пока открыт монитор, мышь не поворачивает игрока. На пусковой она двигает камеру относительно рельсы,
 * а в полёте (как у A-10) рулит самолётом, и камера остаётся на подвесе под носом, направленная вдоль него.
 * Углы применяются у оператора сразу (без задержки сети), а на сервер уходят только для того, чтобы подвес
 * на модели повторял поворот у других игроков. Отдельной кнопки возврата в центр нет: камера остаётся там, где её оставили.
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneCameraClient {
    /** Угол камеры относительно корпуса: yaw положительный вправо, pitch положительный вниз (как в Minecraft). */
    private var camYaw = 0f
    private var camPitch = 0f

    private var anchorValid = false
    private var anchorYaw = 0f
    private var anchorPitch = 0f

    private var sentYaw = 0f
    private var sentPitch = 0f

    // Отдельное сглаженное состояние только для визуального подвеса у оператора.
    // Командные углы обновляются сразу, а модель быстро догоняет их без ступенек.
    private var renderedGimbalYaw = 0f
    private var renderedGimbalPitch = 0f
    private var gimbalRenderInitialized = false
    private var lastGimbalRenderNanos = 0L

    // Сглаживание только позиции изображения оператора. Физическая позиция сущности остаётся серверной.
    private var smoothedCameraPosition: Vec3? = null
    private var lastCameraTarget: Vec3? = null
    private var cameraSmoothingVelocity: Vec3 = Vec3.ZERO
    private var cameraTargetVelocity: Vec3 = Vec3.ZERO
    private var smoothedEntityId = -1
    private var lastSmoothingNanos = 0L

    /** True only while the local player is remotely operating a linked Wing Drone monitor.
     * Used by the render-dispatcher mixin to keep the stationary operator visible from the drone camera.
     */
    @JvmStatic
    fun shouldRenderLocalOperator(): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        return isActive(player)
    }

    private fun isActive(player: LocalPlayer): Boolean {
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        // И на летящем аппарате, и на лежащем на пусковой: камера подвижна в обоих случаях
        return tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
    }

    private fun firstPersonCamera(): Boolean {
        val type = Minecraft.getInstance().options.cameraType
        return type == net.minecraft.client.CameraType.FIRST_PERSON
    }

    /** Локальный игрок смотрит через камеру именно этого летящего аппарата от первого лица. */
    @JvmStatic
    fun isOperatorView(wingDrone: WingDroneEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (!isActive(player) || !firstPersonCamera()) return false
        return player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == wingDrone.stringUUID
    }

    /**
     * Локальные углы подвеса для мгновенного отображения на клиенте оператора.
     * Серверная синхронизация остаётся источником углов для всех остальных игроков.
     */
    @JvmStatic
    fun localGimbalAngles(wingDrone: WingDroneEntity): FloatArray? {
        val player = Minecraft.getInstance().player ?: return null
        if (!isActive(player)) return null
        if (player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) != wingDrone.stringUUID) return null

        val now = System.nanoTime()
        if (!gimbalRenderInitialized) {
            renderedGimbalYaw = camYaw
            renderedGimbalPitch = camPitch
            gimbalRenderInitialized = true
            lastGimbalRenderNanos = now
        } else {
            val dt = ((now - lastGimbalRenderNanos) / 1_000_000_000.0).coerceIn(0.0, 0.05)
            lastGimbalRenderNanos = now
            // Время отклика около 35 мс: камера быстро реагирует на резкий ввод,
            // но не перескакивает между углами при движении мыши.
            val alpha = (1.0 - kotlin.math.exp(-dt / 0.035)).toFloat().coerceIn(0f, 1f)
            renderedGimbalYaw = Mth.rotLerp(alpha, renderedGimbalYaw, camYaw)
            renderedGimbalPitch = Mth.lerp(alpha, renderedGimbalPitch, camPitch)
        }
        return floatArrayOf(renderedGimbalYaw, renderedGimbalPitch)
    }

    /** Локальный игрок смотрит через камеру аппарата, который лежит на этой пусковой, от первого лица. */
    @JvmStatic
    fun isOperatorView(launcher: com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (!isActive(player) || !firstPersonCamera()) return false
        return player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_LAUNCHER) == launcher.stringUUID
    }

    /** Подвес на модели синхронизируется только у летящего аппарата (на пусковой пакет слать некому). */
    private fun flyingDrone(player: LocalPlayer): Boolean {
        val id = player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) ?: return false
        return id.isNotBlank() && id != "none"
    }

    /** Вызывается каждый кадр из CameraMixin: переводит движение мыши в поворот камеры и возвращает взгляд игрока на место. */
    @JvmStatic
    fun applyMouse(player: LocalPlayer) {
        if (!isActive(player)) return
        if (!anchorValid) {
            anchorValid = true
            anchorYaw = player.yRot
            anchorPitch = player.xRot.coerceIn(-60f, 60f)
            camYaw = 0f
            camPitch = 0f
        }
        val dy = Mth.wrapDegrees(player.yRot - anchorYaw)
        val dp = player.xRot - anchorPitch
        if (dy != 0f || dp != 0f) {
            // При оптическом приближении камера двигается медленнее, чтобы можно было целиться точно
            val zoom = WingDroneZoomHandler.getZoom().toFloat().coerceAtLeast(1f)
            camYaw = (camYaw + dy / zoom).coerceIn(-WingDroneEntity.CAMERA_MAX_YAW, WingDroneEntity.CAMERA_MAX_YAW)
            camPitch = (camPitch + dp / zoom).coerceIn(WingDroneEntity.CAMERA_MIN_PITCH, WingDroneEntity.CAMERA_MAX_PITCH)
        }
        holdPlayerLook(player)
    }

    private fun holdPlayerLook(player: LocalPlayer) {
        player.yRot = anchorYaw
        player.yRotO = anchorYaw
        player.xRot = anchorPitch
        player.xRotO = anchorPitch
        player.yHeadRot = anchorYaw
        player.yHeadRotO = anchorYaw
    }

    /**
     * Направление камеры в мире. Подвес стабилизирован по крену: камера поворачивается относительно корпуса
     * (курс и тангаж аппарата), крен корпуса на картинку не влияет. Возвращает [yaw, pitch].
     */
    @JvmStatic
    fun composeView(bodyYaw: Float, bodyPitch: Float): FloatArray {
        if (camYaw == 0f && camPitch == 0f) return floatArrayOf(bodyYaw, bodyPitch)
        val forward = Vec3.directionFromRotation(bodyPitch, bodyYaw)
        val left = Vec3(0.0, 1.0, 0.0).cross(forward)
        if (left.lengthSqr() < 1.0e-6) return floatArrayOf(bodyYaw + camYaw, (bodyPitch + camPitch).coerceIn(-90f, 90f))
        val leftN = left.normalize()
        val up = forward.cross(leftN)
        val local = Vec3.directionFromRotation(camPitch, camYaw)
        val w = forward.scale(local.z).add(leftN.scale(local.x)).add(up.scale(local.y))
        val yaw = Math.toDegrees(atan2(-w.x, w.z)).toFloat()
        val pitch = (-Math.toDegrees(asin(w.y.coerceIn(-1.0, 1.0)))).toFloat()
        return floatArrayOf(yaw, pitch)
    }

    /**
     * Переводит углы камеры из стабилизированной по крену системы (как в [composeView]) в систему накренённого корпуса,
     * в которой висят кости camera_yaw/camera_pitch. Положительный bank = правый крен (как в WingDroneRenderer).
     * Возвращает [yaw вправо, pitch вниз] относительно корпуса, градусы.
     */
    @JvmStatic
    fun gimbalBodyAngles(yaw: Float, pitch: Float, bankDegrees: Float): FloatArray {
        if (abs(bankDegrees) < 0.01f) return floatArrayOf(yaw, pitch)
        // Направление в стабилизированной системе: f вперёд, l влево, u вверх
        val yawR = yaw * Mth.DEG_TO_RAD
        val pitchR = pitch * Mth.DEG_TO_RAD
        val f = Mth.cos(yawR) * Mth.cos(pitchR)
        val l = -Mth.sin(yawR) * Mth.cos(pitchR)
        val u = -Mth.sin(pitchR)
        // Правый крен на bank: левое крыло вверх. Проекции на оси корпуса.
        val b = bankDegrees * Mth.DEG_TO_RAD
        val lb = l * Mth.cos(b) + u * Mth.sin(b)
        val ub = u * Mth.cos(b) - l * Mth.sin(b)
        val bodyPitch = (-Math.toDegrees(asin(ub.toDouble().coerceIn(-1.0, 1.0)))).toFloat()
        // Почти вертикально вниз курс подвеса не определён: оставляем заданный, чтобы кость не металась
        val horizontal = kotlin.math.sqrt((f * f + lb * lb).toDouble())
        val bodyYaw = if (horizontal < 0.03) yaw else Math.toDegrees(atan2(-lb.toDouble(), f.toDouble())).toFloat()
        return floatArrayOf(bodyYaw, bodyPitch)
    }

    /**
     * Точка бортовой камеры в мире: центр объектива подвеса под носом модели плюс небольшой вынос вдоль взгляда.
     * Координаты пересчитаны из geo (пивот camera_pitch 0, 8.9, -24.1 px) с учётом масштаба кости geran 0.5
     * вокруг её пивота (0, 12, 0), разворота GeckoLib на 180 градусов и MODEL_SCALE 1.2 в WingDroneRenderer.
     * Поворот корпуса тот же, что у рендера: курс, тангаж, крен.
     */
    @JvmStatic
    fun onboardCameraPosition(
        x: Double, y: Double, z: Double,
        bodyYaw: Float, bodyPitch: Float, bankDegrees: Float,
        viewYaw: Float, viewPitch: Float
    ): Vec3 {
        val forward = Vec3.directionFromRotation(bodyPitch, bodyYaw)
        var left = Vec3(0.0, 1.0, 0.0).cross(forward)
        left = if (left.lengthSqr() < 1.0e-6) {
            val yawR = bodyYaw * Mth.DEG_TO_RAD
            Vec3(Mth.cos(yawR).toDouble(), 0.0, Mth.sin(yawR).toDouble())
        } else left.normalize()
        val up = forward.cross(left)
        val b = Math.toRadians(bankDegrees.toDouble())
        val upB = up.scale(kotlin.math.cos(b)).subtract(left.scale(kotlin.math.sin(b)))
        val view = Vec3.directionFromRotation(viewPitch, viewYaw)
        return Vec3(x, y, z)
            .add(upB.scale(CAMERA_PIVOT_UP - CAMERA_DROP))
            .add(forward.scale(CAMERA_PIVOT_FORWARD))
            .add(view.scale(CAMERA_LENS_OFFSET))
    }

    /** Пивот camera_pitch в системе корпуса (блоки): 1.2 * (0.75 + 0.5 * (8.9/16 - 0.75)) и 1.2 * 0.5 * 24.1/16. */
    private const val CAMERA_PIVOT_UP = 0.78375
    private const val CAMERA_PIVOT_FORWARD = 0.90375
    /**
     * Опускание глаза под подвес (вниз по оси корпуса). Ближняя плоскость отсечения Minecraft (0.05 блока) режет всё, что ближе к
     * камере; пивот подвеса стоит всего в ~0.1 блока под фюзеляжем, и при взгляде вверх/назад корпус оказывался ближе плоскости,
     * то есть разрезался, и сквозь него были видны внутренности модели. С опусканием на 0.09 блока при любом повороте подвеса
     * (в том числе с учётом крена) ближайшая грань корпуса дальше 0.05 блока, а углы обзора не ограничены.
     */
    private const val CAMERA_DROP = 0.09

    /** Вынос глаза вперёд от пивота: 1.6 px модели * 0.6 / 16, сразу перед стеклом объектива (оно на 1.12 px). */
    private const val CAMERA_LENS_OFFSET = 0.06

    /**
     * Оператор для остальных игроков просто стоит (как у FPV-монитора): взгляд игрока всегда возвращается на якорь
     * до того, как клиент отправит свой поворот серверу (PlayerTickEvent выполняется до sendPosition).
     */
    @SubscribeEvent
    fun onLocalPlayerTick(event: TickEvent.PlayerTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val player = event.player as? LocalPlayer ?: return
        if (player !== Minecraft.getInstance().player) return
        applyMouse(player)
    }

    /**
     * Запасной путь: если аппарат или пусковая сейчас не найдены (не прогружены), CameraMixin не доходит до applyMouse,
     * и мышь повернула бы игрока. Событие приходит в каждом кадре до настройки камеры; повторный вызов безвреден.
     */
    @SubscribeEvent
    fun onComputeCameraAngles(event: ViewportEvent.ComputeCameraAngles) {
        val player = Minecraft.getInstance().player ?: return
        applyMouse(player)
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val player = Minecraft.getInstance().player ?: run { anchorValid = false; resetCameraSmoothing(); return }
        if (!isActive(player)) {
            if (anchorValid) {
                // Монитор закрыт: взгляд игрока возвращается как был, подвес на модели плавно возвращается в центр
                holdPlayerLook(player)
                anchorValid = false
                camYaw = 0f
                camPitch = 0f
                gimbalRenderInitialized = false
                lastGimbalRenderNanos = 0L
                resetCameraSmoothing()
                sendCamera()
            }
            return
        }
        if (!flyingDrone(player)) return
        // Передаём малые движения подвеса каждый клиентский тик: это убирает ступенчатость
        // у наблюдателей, а локальный оператор видит подвес без ожидания серверного пакета.
        if (abs(camYaw - sentYaw) > 0.1f || abs(camPitch - sentPitch) > 0.1f) {
            sendCamera()
        }
    }


    /**
     * Сглаживает сетевые микрокоррекции позиции в видеопотоке монитора.
     * Критически затухающий spring не меняет позицию самой сущности, столкновения или серверную физику.
     * Сбрасывается при смене аппарата/телепортации, чтобы не тянуть камеру через весь мир.
     */
    @JvmStatic
    fun smoothCameraPosition(drone: WingDroneEntity, target: Vec3): Vec3 {
        val now = System.nanoTime()
        val current = smoothedCameraPosition
        if (current == null || smoothedEntityId != drone.id || current.distanceToSqr(target) > 64.0) {
            smoothedCameraPosition = target
            lastCameraTarget = target
            cameraSmoothingVelocity = Vec3.ZERO
            cameraTargetVelocity = Vec3.ZERO
            smoothedEntityId = drone.id
            lastSmoothingNanos = now
            return target
        }

        val elapsed = if (lastSmoothingNanos == 0L) 1.0 / 60.0
            else ((now - lastSmoothingNanos) / 1_000_000_000.0).coerceIn(0.0, 0.05)
        lastSmoothingNanos = now
        if (elapsed <= 0.0) return current

        // Оцениваем скорость целевой точки и подаём её в spring как feed-forward:
        // камера сглаживает микрокоррекции, но не отстаёт на метр при постоянном полёте.
        val previousTarget = lastCameraTarget ?: target
        val measuredTargetVelocity = target.subtract(previousTarget).scale(1.0 / elapsed)
        val boundedTargetVelocity = if (measuredTargetVelocity.lengthSqr() > 1600.0)
            measuredTargetVelocity.normalize().scale(40.0) else measuredTargetVelocity
        cameraTargetVelocity = cameraTargetVelocity.lerp(boundedTargetVelocity, 0.35)
        lastCameraTarget = target

        // Несколько маленьких шагов делают spring устойчивым при низком FPS.
        val steps = kotlin.math.ceil(elapsed / (1.0 / 120.0)).toInt().coerceIn(1, 6)
        val dt = elapsed / steps
        val omega = 28.0
        var position: Vec3 = current
        var velocity = cameraSmoothingVelocity
        repeat(steps) {
            val displacement = target.subtract(position)
            val velocityError = cameraTargetVelocity.subtract(velocity)
            val acceleration = displacement.scale(omega * omega)
                .add(velocityError.scale(2.0 * omega))
            velocity = velocity.add(acceleration.scale(dt))
            position = position.add(velocity.scale(dt))
        }
        cameraSmoothingVelocity = velocity
        smoothedCameraPosition = position
        return position
    }

    private fun resetCameraSmoothing() {
        smoothedCameraPosition = null
        lastCameraTarget = null
        cameraSmoothingVelocity = Vec3.ZERO
        cameraTargetVelocity = Vec3.ZERO
        smoothedEntityId = -1
        lastSmoothingNanos = 0L
    }

    private fun sendCamera() {
        sentYaw = camYaw
        sentPitch = camPitch
        sendPacketToServer(WingDroneCameraMessage(camYaw, camPitch))
    }
}
