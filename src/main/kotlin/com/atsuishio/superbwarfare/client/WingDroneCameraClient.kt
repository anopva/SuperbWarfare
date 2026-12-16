package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.message.send.WingDroneCameraMessage
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Камера Wing Drone. Пока открыт монитор, мышь не поворачивает игрока. На пусковой она двигает камеру относительно рельсы,
 * а в полёте рулит аппаратом; камерой в полёте мышь двигает только при зажатой клавише свободного обзора.
 * Углы применяются у оператора сразу (без задержки сети), а на сервер уходят только для того, чтобы подвес
 * на модели повторял поворот у других игроков. После отпускания клавиши камера возвращается в центр.
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneCameraClient {
    /** Угол камеры относительно корпуса: yaw положительный вправо, pitch положительный вниз (как в Minecraft). */
    private var camYaw = 0f
    private var camPitch = 0f

    /** Движение мыши, накопленное за тик для руления, и текущее положение виртуального джойстика. */
    private var mouseDx = 0f
    private var mouseDy = 0f
    private var stickPitch = 0f
    private var stickRoll = 0f
    private var lastRecenterNanos = 0L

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
    private var lastSmoothFrameKey = Double.NaN

    /** True only while the local player is remotely operating a linked Wing Drone monitor.
     * Used by the render-dispatcher mixin to keep the stationary operator visible from the drone camera.
     */
    @JvmStatic
    fun shouldRenderLocalOperator(): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        return isCameraOnDrone(player)
    }

    private var farViewTick = Int.MIN_VALUE
    private var farViewCached = false

    /**
     * Нужно ли рисовать далёких мобов и игроков: камера стоит на аппарате. Ваниль не рисует существо дальше
     * примерно 64 блоков от камеры (по размеру его хитбокса), а аппарат смотрит на сотни блоков.
     * Результат пересчитывается раз в тик, потому что спрашивают его по разу на каждое существо за кадр.
     */
    @JvmStatic
    fun farEntitiesVisible(): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (farViewTick != player.tickCount) {
            farViewTick = player.tickCount
            farViewCached = isCameraOnDrone(player)
        }
        return farViewCached
    }

    /**
     * Камера игрока сейчас действительно стоит на аппарате: монитор включён и подключён, а летящий аппарат или пусковая с аппаратом
     * на рельсе найдены (то же условие, по которому CameraMixin подменяет камеру). Если аппарат не прогружен, камера остаётся
     * обычной, и руку игрока, как у FPV (там рука скрывается только когда дрон найден), прятать не нужно.
     */
    @JvmStatic
    fun isCameraOnDrone(player: LocalPlayer): Boolean {
        if (!isActive(player)) return false
        val stack = player.mainHandItem
        if (WingDroneMonitorItem.findWingDrone(player.level(), stack) != null) return true
        val launcherId = stack.tag?.getString(WingDroneMonitorItem.LINKED_LAUNCHER)
        val launcher = launcherId?.let { EntityFindUtil.findEntity(player.level(), it) } as? WingDroneLauncherEntity
        return launcher?.hasDrone() == true || handoffView() != null
    }

    /** Последний кадр камеры на направляющей. */
    class RailView(val yaw: Float, val pitch: Float, val position: Vec3, val nanos: Long)

    private var railView: RailView? = null

    /** Сколько держать кадр направляющей, пока клиент не получил новый аппарат и новую привязку монитора. */
    private const val HANDOFF_NANOS = 300_000_000L

    @JvmStatic
    fun rememberRailView(yaw: Float, pitch: Float, position: Vec3) {
        railView = RailView(yaw, pitch, position, System.nanoTime())
    }

    /**
     * В момент пуска пусковая, аппарат и предмет-монитор синхронизируются разными пакетами. В этом промежутке камера
     * возвращалась к игроку и в кадр попадала его рука с монитором (тёмная вспышка). Пока он длится, держим вид с рельсы.
     */
    @JvmStatic
    fun handoffView(): RailView? = railView?.takeIf { System.nanoTime() - it.nanos < HANDOFF_NANOS }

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

    /**
     * Корпус аппарата скрывается от его же бортовой камеры, только когда камера отстала от штатной точки.
     * Камера стоит на сглаживающей пружине; на подвисаниях кадра (включение тепловизора) и на паузе (камера заморожена,
     * а модель продолжает рисоваться по текущей интерполяции) она оказывается сбоку от корпуса, и тёмный нос
     * закрывает экран чёрной глыбой. В штатном положении (и при свободном обзоре, он только поворачивает взгляд)
     * отставание около нуля, и корпус виден как обычно. Модель «рисуется» с нулевой прозрачностью, поэтому дым из трубы работает.
     */
    @JvmStatic
    fun hideOwnBody(wingDrone: WingDroneEntity): Boolean {
        // Модель в виде оператора рисуется ровно в сглаженной точке камеры (см. [operatorBodyOffset]), поэтому камера
        // не может оказаться сбоку от корпуса, и прятать его не нужно. Раньше корпус пропадал и появлялся при превышении
        // отставания, что тоже читалось как рывок при взгляде назад.
        return false
    }

    /**
     * Смещение, на которое нужно сдвинуть модель при рисовании от первого лица оператора, чтобы она стояла в той же
     * сглаженной точке, что и бортовая камера. Камера стоит на пружине ([smoothCameraPosition]), а модель по умолчанию
     * рисуется по обычной интерполяции позиции сущности. Это две разные траектории, и при свободном обзоре назад разница
     * между ними была видна как тряска и рывки аппарата. Со смещением камера и модель двигаются как одно целое.
     * Физика, хитбокс и серверная позиция не меняются.
     */
    @JvmStatic
    fun operatorBodyOffset(wingDrone: WingDroneEntity): Vec3 {
        if (cameraLagEntityId != wingDrone.id) return Vec3.ZERO
        if (!isOperatorView(wingDrone)) return Vec3.ZERO
        return cameraRenderOffset
    }

    /** Сглаженная позиция камеры минус сырая позиция (интерполированная по кадру) за последний кадр. */
    private var cameraRenderOffset: Vec3 = Vec3.ZERO

    private var cameraLag = 0.0
    private var cameraLagEntityId = -1

    /** Локальный игрок смотрит через камеру именно этого летящего аппарата от первого лица. */
    @JvmStatic
    fun isOperatorView(wingDrone: WingDroneEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (!isActive(player) || !firstPersonCamera()) return false
        if (player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == wingDrone.stringUUID) return true
        // Пуск: аппарат уже появился, а привязка монитора ещё не пришла. Камера стоит внутри него, фюзеляж скрываем
        val held = handoffView() ?: return false
        return wingDrone.position().distanceToSqr(held.position) < 4.0
    }

    /** Локальный игрок смотрит от первого лица через камеру аппарата, лежащего на рельсе именно этой пусковой. */
    @JvmStatic
    fun isOperatorViewOnRail(launcher: WingDroneLauncherEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (!isActive(player) || !firstPersonCamera()) return false
        return player.mainHandItem.tag?.getString(WingDroneMonitorItem.LINKED_LAUNCHER) == launcher.stringUUID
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
        // Пауза: реальное время идёт, а игра стоит. Подвес не должен «доезжать» до цели на паузе, кадр остаётся замороженным
        if (gimbalRenderInitialized && Minecraft.getInstance().isPaused) {
            lastGimbalRenderNanos = now
            return floatArrayOf(renderedGimbalYaw, renderedGimbalPitch)
        }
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

    /**
     * Ключ текущего кадра: тик игрока плюс дробная часть тика. Меняется каждый кадр и не меняется внутри одного кадра,
     * поэтому по нему отсекаются повторные вызовы за кадр (миксин, запасное событие и т. п.).
     */
    private fun frameKey(player: LocalPlayer): Double = player.tickCount + Minecraft.getInstance().frameTime.toDouble()

    private var lastMouseFrameKey = Double.NaN

    /**
     * Единая точка входа для кадра: переводит движение мыши в поворот камеры и возвращает взгляд игрока на место.
     * Выполняется не больше одного раза за кадр, сколько бы мест её ни вызывало (CameraMixin, запасное событие ViewportEvent).
     * Раз в тик то же самое делает [onLocalPlayerTick] напрямую через [applyMouseNow].
     */
    @JvmStatic
    fun applyMouse(player: LocalPlayer) {
        if (!isActive(player)) return
        val key = frameKey(player)
        if (key == lastMouseFrameKey) return
        lastMouseFrameKey = key
        applyMouseNow(player)
    }

    private fun applyMouseNow(player: LocalPlayer) {
        if (!isActive(player)) return
        // Пауза: возврат подвеса в центр идёт по реальному времени, на паузе его замораживаем
        if (Minecraft.getInstance().isPaused) {
            lastRecenterNanos = System.nanoTime()
            return
        }
        if (!anchorValid) {
            anchorValid = true
            anchorYaw = player.yRot
            anchorPitch = player.xRot.coerceIn(-60f, 60f)
            camYaw = 0f
            camPitch = 0f
        }
        val dy = Mth.wrapDegrees(player.yRot - anchorYaw)
        val dp = player.xRot - anchorPitch
        val flying = flyingDrone(player)
        val steering = flying && !WingDroneKeyMappings.isHeld(WingDroneKeyMappings.FREE_LOOK) && !WingDroneControlClient.autopilotEnabled
        // Без клавиши обзора камера в полёте плавно возвращается по курсу аппарата
        val now = System.nanoTime()
        val dt = ((now - lastRecenterNanos) / 1_000_000_000.0).coerceIn(0.0, 0.05)
        lastRecenterNanos = now
        if (steering) {
            val keep = kotlin.math.exp(-dt / RECENTER_SECONDS).toFloat()
            camYaw *= keep
            camPitch *= keep
            val zoom = WingDroneZoomHandler.getZoom().toFloat().coerceAtLeast(1f)
            mouseDx += dy / zoom
            mouseDy += dp / zoom
        } else if (dy != 0f || dp != 0f) {
            // При оптическом приближении камера двигается медленнее, чтобы можно было целиться точно
            val zoom = WingDroneZoomHandler.getZoom().toFloat().coerceAtLeast(1f)
            camYaw = (camYaw + dy / zoom).coerceIn(-WingDroneEntity.CAMERA_MAX_YAW, WingDroneEntity.CAMERA_MAX_YAW)
            camPitch = (camPitch + dp / zoom).coerceIn(WingDroneEntity.CAMERA_MIN_PITCH, WingDroneEntity.CAMERA_MAX_PITCH)
        }
        holdPlayerLook(player)
    }

    /**
     * Раз в тик: мышь отклоняет виртуальный джойстик, без движения он сам возвращается в центр.
     * Возвращает [тангаж (плюс = вниз), крен (плюс = вправо)], -1..1.
     */
    fun tickStick(): FloatArray {
        stickPitch = (stickPitch * STICK_HOLD + mouseDy / STICK_RANGE).coerceIn(-1f, 1f)
        stickRoll = (stickRoll * STICK_HOLD + mouseDx / STICK_RANGE).coerceIn(-1f, 1f)
        mouseDx = 0f
        mouseDy = 0f
        if (abs(stickPitch) < 0.01f) stickPitch = 0f
        if (abs(stickRoll) < 0.01f) stickRoll = 0f
        return floatArrayOf(stickPitch, stickRoll)
    }

    private fun resetStick() {
        mouseDx = 0f
        mouseDy = 0f
        stickPitch = 0f
        stickRoll = 0f
    }

    /** Чувствительность: сколько градусов поворота мыши дают полное отклонение (меньше = острее). */
    private const val STICK_RANGE = 12f
    /** Доля отклонения, которая сохраняется за тик (больше = джойстик дольше держится). */
    private const val STICK_HOLD = 0.75f
    private const val RECENTER_SECONDS = 0.12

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
            // Модель вращается вокруг своего центра, а не вокруг начала сущности: поправка к расчёту «вокруг начала»
            .add(Vec3(0.0, MODEL_CENTER_Y, 0.0))
            .subtract(upB.scale(MODEL_CENTER_Y))
    }

    /** Высота центра модели над началом сущности, блоков (пивот geran 12 px * 1.2 / 16): вокруг неё модель поворачивается при рисовании. */
    const val MODEL_CENTER_Y = 0.9

    /**
     * Визуальная поправка старта. На рельсе начало модели стоит в точке аппарата, а летящая модель рисуется вокруг центра
     * (на 0,45 блока выше). Без поправки аппарат в момент пуска подпрыгивал. На разбеге поправка полная,
     * после схода с рельсы плавно исчезает за [LAUNCH_BLEND_TICKS] тиков. Физика не меняется.
     */
    @JvmStatic
    fun launchOffset(flightTicks: Int, partialTick: Float, yaw: Float, pitch: Float): Vec3 {
        val t = if (flightTicks <= 0) 0f else flightTicks - 1 + partialTick
        val u = (t / LAUNCH_BLEND_TICKS).coerceIn(0f, 1f)
        val weight = 1.0 - (u * u * u * (u * (u * 6f - 15f) + 10f)).toDouble()
        if (weight <= 0.0) return Vec3.ZERO
        val up = Vec3.directionFromRotation(pitch - 90f, yaw)
        return up.scale(MODEL_CENTER_Y / 2.0).subtract(0.0, MODEL_CENTER_Y, 0.0).scale(weight)
    }

    private const val LAUNCH_BLEND_TICKS = 30f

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
        // Тик не привязан к кадру, поэтому защиту «раз за кадр» здесь не используем
        applyMouseNow(player)
    }

    /**
     * Запасной путь: если аппарат или пусковая сейчас не найдены (не прогружены), CameraMixin не доходит до applyMouse,
     * и мышь повернула бы игрока. Событие приходит в каждом кадре; если миксин уже отработал в этом кадре,
     * [applyMouse] второй раз ничего не делает.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onComputeCameraAngles(event: ViewportEvent.ComputeCameraAngles) {
        val player = Minecraft.getInstance().player ?: return
        applyMouse(player)
        // Крен картинки добавляется последним (LOWEST): штатный ClientEventHandler читает event.roll при тряске и пишет
        // результат в свой cameraRoll, который миксин мода применяет ещё раз, поэтому наш крен не должен попасть к нему раньше.
        val roll = operatorRoll(player, event.partialTick.toFloat())
        if (roll != 0f) event.roll = event.roll + roll
    }

    /**
     * Крен картинки бортовой камеры, градусы (плюс = правый крен, как у FPV: ZP по знаку крена корпуса).
     * Подвес поворачивается относительно корпуса, поэтому крен берётся как проекция оси крена (нос корпуса) на направление
     * взгляда: смотрим вперёд - полный крен, вбок или вниз - почти ноль, назад - обратный знак. Масштаб задаёт
     * [WingDroneClientConfig.CAMERA_ROLL] (0 = стабилизированный горизонт). Только вид от первого лица и только в полёте.
     * Тот же угол HUD вычитает из наклона прицельной планки, чтобы крен не учитывался дважды.
     */
    @JvmStatic
    fun operatorRoll(player: LocalPlayer, partialTick: Float): Float {
        if (!isActive(player) || !firstPersonCamera() || !flyingDrone(player)) return 0f
        val factor = WingDroneClientConfig.CAMERA_ROLL.get().toFloat()
        if (factor == 0f) return 0f
        val drone = WingDroneMonitorItem.findWingDrone(player.level(), player.mainHandItem) ?: return 0f
        val bodyYaw = Mth.rotLerp(partialTick, drone.yRotO, drone.yRot)
        val bodyPitch = Mth.lerp(partialTick, drone.xRotO, drone.xRot)
        val view = composeView(bodyYaw, bodyPitch)
        val along = Vec3.directionFromRotation(view[1], view[0])
            .dot(Vec3.directionFromRotation(bodyPitch, bodyYaw)).toFloat()
        return drone.getBank(partialTick) * along * factor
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
                lastMouseFrameKey = Double.NaN
                camYaw = 0f
                camPitch = 0f
                resetStick()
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
        val result = smoothCameraPositionImpl(drone, target)
        cameraRenderOffset = result.subtract(target)
        cameraLag = result.distanceTo(target)
        cameraLagEntityId = drone.id
        return result
    }

    private fun smoothCameraPositionImpl(drone: WingDroneEntity, target: Vec3): Vec3 {
        // Второй вызов в том же кадре (другой мод, второй проход камеры) не должен продвигать spring ещё раз:
        // отдаём уже посчитанную для этого кадра позицию.
        val frame = Minecraft.getInstance().player?.let { frameKey(it) } ?: Double.NaN
        val cached = smoothedCameraPosition
        if (cached != null && smoothedEntityId == drone.id && !frame.isNaN() && frame == lastSmoothFrameKey) return cached
        lastSmoothFrameKey = frame
        // Пауза: пружина камеры не продвигается, иначе камера уезжала бы к цели, пока мир стоит
        if (Minecraft.getInstance().isPaused && cached != null && smoothedEntityId == drone.id) {
            lastSmoothingNanos = System.nanoTime()
            return cached
        }
        val omega = WingDroneClientConfig.CAMERA_SMOOTHING.get()
        if (omega <= 0.0) {
            // Сглаживание выключено в конфиге: камера стоит ровно в позиции сущности, состояние сбрасывается без рывка при включении
            smoothedCameraPosition = target
            lastCameraTarget = target
            cameraSmoothingVelocity = Vec3.ZERO
            cameraTargetVelocity = Vec3.ZERO
            smoothedEntityId = drone.id
            lastSmoothingNanos = System.nanoTime()
            return target
        }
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
        val boundedTargetVelocity = if (measuredTargetVelocity.lengthSqr() > 6400.0)
            measuredTargetVelocity.normalize().scale(80.0) else measuredTargetVelocity
        cameraTargetVelocity = cameraTargetVelocity.lerp(boundedTargetVelocity, 0.35)
        lastCameraTarget = target

        // Несколько маленьких шагов делают spring устойчивым при низком FPS.
        val steps = kotlin.math.ceil(elapsed / (1.0 / 120.0)).toInt().coerceIn(1, 6)
        val dt = elapsed / steps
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

    // ---- Внешний вид (третье лицо): дистанция и столкновение со стенами ----

    private const val MIN_3P_DISTANCE = 2.0
    private const val MAX_3P_DISTANCE = 20.0
    private const val DEFAULT_3P_DISTANCE = 4.0
    /** Постоянная времени плавного изменения дистанции, секунды. */
    private const val DISTANCE_TIME_CONSTANT = 0.08
    /** Насколько камера не доходит до стены, блоков (ближняя плоскость отсечения Minecraft - 0.05). */
    private const val CLIP_MARGIN = 0.35

    private var thirdPersonDistanceTarget = DEFAULT_3P_DISTANCE
    private var thirdPersonDistanceLerp = DEFAULT_3P_DISTANCE
    private var lastDistanceNanos = 0L
    private var lastDistanceFrameKey = Double.NaN

    /** Колесо мыши (Alt + колесо в третьем лице): вверх - ближе, вниз - дальше. Значение сохраняется между включениями монитора. */
    @JvmStatic
    fun adjustThirdPersonDistance(scroll: Double) {
        thirdPersonDistanceTarget = (thirdPersonDistanceTarget - scroll).coerceIn(MIN_3P_DISTANCE, MAX_3P_DISTANCE)
    }

    /**
     * Текущая (сглаженная по времени кадра) дистанция внешней камеры от аппарата, блоков. Повторный вызов в том же кадре
     * отдаёт то же значение: сглаживание продвигается один раз за кадр.
     */
    @JvmStatic
    fun thirdPersonDistance(): Double {
        val player = Minecraft.getInstance().player ?: return thirdPersonDistanceTarget
        val frame = frameKey(player)
        if (frame == lastDistanceFrameKey) return thirdPersonDistanceLerp
        lastDistanceFrameKey = frame
        val now = System.nanoTime()
        if (Minecraft.getInstance().isPaused) {
            lastDistanceNanos = now
            return thirdPersonDistanceLerp
        }
        val dt = if (lastDistanceNanos == 0L) 0.0 else ((now - lastDistanceNanos) / 1_000_000_000.0).coerceIn(0.0, 0.1)
        lastDistanceNanos = now
        thirdPersonDistanceLerp = Mth.lerp(
            1.0 - kotlin.math.exp(-dt / DISTANCE_TIME_CONSTANT), thirdPersonDistanceLerp, thirdPersonDistanceTarget
        )
        return thirdPersonDistanceLerp
    }

    /**
     * Не даёт внешней камере уйти внутрь блоков (у FPV это делает getMaxZoom): луч от самолёта к желаемой точке камеры,
     * при попадании в блок камера останавливается чуть раньше стены. Жидкости не учитываются.
     */
    @JvmStatic
    fun clipCamera(origin: Vec3, desired: Vec3): Vec3 {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return desired
        val player = mc.player ?: return desired
        val delta = desired.subtract(origin)
        val length = delta.length()
        if (length < 1.0e-4) return desired
        val hit = level.clip(ClipContext(origin, desired, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player))
        if (hit.type != HitResult.Type.BLOCK) return desired
        val hitDistance = origin.distanceTo(hit.location)
        val t = ((hitDistance - CLIP_MARGIN).coerceAtLeast(0.0)) / length
        return origin.add(delta.scale(t))
    }

    /** Новый аппарат начинает с подвесом по центру и свежим сглаживанием: вызывает [WingDroneSessionClient], когда прежний аппарат пропал. */
    @JvmStatic
    fun resetSession() {
        anchorValid = false
        lastMouseFrameKey = Double.NaN
        camYaw = 0f
        camPitch = 0f
        resetStick()
        gimbalRenderInitialized = false
        lastGimbalRenderNanos = 0L
        railView = null
        resetCameraSmoothing()
    }

    private fun resetCameraSmoothing() {
        smoothedCameraPosition = null
        lastCameraTarget = null
        cameraSmoothingVelocity = Vec3.ZERO
        cameraTargetVelocity = Vec3.ZERO
        smoothedEntityId = -1
        lastSmoothingNanos = 0L
        lastSmoothFrameKey = Double.NaN
        cameraRenderOffset = Vec3.ZERO
        cameraLagEntityId = -1
    }

    private fun sendCamera() {
        sentYaw = camYaw
        sentPitch = camPitch
        sendPacketToServer(WingDroneCameraMessage(camYaw, camPitch))
    }
}
