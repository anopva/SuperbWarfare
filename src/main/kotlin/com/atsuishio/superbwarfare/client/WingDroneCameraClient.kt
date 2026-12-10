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
 * Подвижная камера Wing Drone. Пока открыт монитор, мышь не поворачивает игрока, а двигает камеру относительно корпуса.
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
    private var tickCounter = 0

    private fun isActive(player: LocalPlayer): Boolean {
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        // И на летящем аппарате, и на лежащем на пусковой: камера подвижна в обоих случаях
        return tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
    }

    private fun firstPersonCamera(): Boolean {
        val type = Minecraft.getInstance().options.cameraType
        return type == net.minecraft.client.CameraType.FIRST_PERSON || type == net.minecraft.client.CameraType.THIRD_PERSON_BACK
    }

    /** Локальный игрок смотрит через камеру именно этого летящего аппарата от первого лица. */
    @JvmStatic
    fun isOperatorView(wingDrone: WingDroneEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (!isActive(player) || !firstPersonCamera()) return false
        return player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == wingDrone.stringUUID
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
        val player = Minecraft.getInstance().player ?: run { anchorValid = false; return }
        if (!isActive(player)) {
            if (anchorValid) {
                // Монитор закрыт: взгляд игрока возвращается как был, подвес на модели плавно возвращается в центр
                holdPlayerLook(player)
                anchorValid = false
                camYaw = 0f
                camPitch = 0f
                sendCamera()
            }
            return
        }
        if (!flyingDrone(player)) return
        if (tickCounter++ % 2 == 0 && (abs(camYaw - sentYaw) > 0.5f || abs(camPitch - sentPitch) > 0.5f)) {
            sendCamera()
        }
    }

    private fun sendCamera() {
        sentYaw = camYaw
        sentPitch = camPitch
        sendPacketToServer(WingDroneCameraMessage(camYaw, camPitch))
    }
}
