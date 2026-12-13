package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.client.WingDroneCameraClient
import com.atsuishio.superbwarfare.client.WingDroneEngineShake
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.model.GeoModel
import kotlin.math.sin

class WingDroneModel : GeoModel<WingDroneEntity>() {
    override fun getModelResource(animatable: WingDroneEntity): ResourceLocation = loc("geo/wing_drone.geo.json")
    override fun getTextureResource(animatable: WingDroneEntity): ResourceLocation = loc("textures/entity/wing_drone.png")
    override fun getAnimationResource(animatable: WingDroneEntity): ResourceLocation = loc("animations/wing_drone.animation.json")

    override fun setCustomAnimations(
        animatable: WingDroneEntity,
        instanceId: Long,
        animationState: AnimationState<WingDroneEntity>?
    ) {
        super.setCustomAnimations(animatable, instanceId, animationState)
        val partial = animationState?.partialTick?.toFloat() ?: 0f
        animationProcessor.getBone("propeller")?.rotZ =
            Math.toRadians(animatable.getPropellerAngle(partial).toDouble()).toFloat()

        // Дрожание двигателя вместе с винтом на его валу
        WingDroneEngineShake.compute(
            animatable.getEngineVibration(), animatable.getEngineRoughness(), animatable.tickCount + partial
        )
        val shake = WingDroneEngineShake.result
        animationProcessor.getBone("engine")?.let {
            it.posX = shake[0]; it.posY = shake[1]; it.posZ = shake[2]
            it.rotX = shake[3]; it.rotY = shake[4]; it.rotZ = shake[5]
        }
        animationProcessor.getBone("propeller")?.let {
            it.posX = shake[0]; it.posY = shake[1]; it.posZ = shake[2]
            it.rotX = shake[3]; it.rotY = shake[4]
        }

        val crashing = animatable.isCrashing()
        // Крен корпуса целиком задаёт WingDroneRenderer (Axis.ZP, как DroneRenderer у FPV) и CameraMixin.
        // Раньше крен писался ещё и в кость geran: внутри модели (после разворота GeckoLib на 180 градусов)
        // он действует с обратным знаком и полностью гасил крен рендера, поэтому в вираже модель не кренилась.
        // Кость geran здесь не трогаем: ею управляют только анимации (взлёт, кувырок при падении).

        // Подвес камеры. Углы оператора заданы в стабилизированной по крену системе (так считает composeView),
        // а кости висят на накренённом корпусе, поэтому переводим их в систему корпуса с учётом крена:
        // объектив на модели смотрит ровно туда же, куда изображение монитора.
        // На клиенте оператора используем локальный ввод мыши без сетевой задержки,
        // для остальных игроков — серверные синхронизированные углы подвеса.
        val localGimbal = WingDroneCameraClient.localGimbalAngles(animatable)
        val cameraYaw = localGimbal?.get(0) ?: animatable.getGimbalYaw(partial)
        val cameraPitch = localGimbal?.get(1) ?: animatable.getGimbalPitch(partial)
        val bodyAngles = WingDroneCameraClient.gimbalBodyAngles(cameraYaw, cameraPitch, animatable.getBank(partial))
        // Модель смотрит носом в -Z, поэтому положительный rotY GeckoLib поворачивает объектив ВЛЕВО,
        // а положительный rotX поднимает его ВВЕРХ. Углы Minecraft (yaw вправо, pitch вниз) берём с минусом,
        // как у башни/ствола техники мода (VehicleModel: barrel.rotX = -turretXRot).
        animationProcessor.getBone("camera_yaw")?.rotY = -bodyAngles[0] * Mth.DEG_TO_RAD
        animationProcessor.getBone("camera_pitch")?.rotX = -bodyAngles[1] * Mth.DEG_TO_RAD

        // Рули. Угол в градусах в системе Blockbench (как в редакторе).
        var yaw = animatable.getYawSurface(partial)     // +1 поворот влево
        var pitch = animatable.getPitchSurface(partial) // +1 нос вверх
        var flutter = 0f
        // Привод руля: пружина без скачка скорости в начале и в конце хода (команда приходит ступенькой раз в тик).
        // Пружина работает и при падении: иначе в момент подбития рули мгновенно перескакивали в «болтанку».
        val state = surfaceStates.getOrPut(animatable) { SurfaceState(yaw, pitch) }
        state.step(yaw, pitch)
        yaw = state.yaw
        pitch = state.pitch
        if (crashing) {
            // Управления нет: поверхности болтаются потоком; вес болтанки плавно нарастает вместе с неровностью работы двигателя
            val t = animatable.tickCount + partial
            val w = animatable.getEngineRoughness().coerceIn(0f, 1f)
            yaw += (sin(t * 0.9f) - yaw) * w
            pitch += (sin(t * 1.3f + 1f) - pitch) * w
            flutter = w
        }

        // Элевон (бесхвостка): нос вверх, обе задние кромки вверх. Крен: левая кромка вверх и правая вниз при левом повороте.
        // Положительное значение здесь = задняя кромка вверх.
        // Предел хода как у реальных элевонов (около ±30°): при полном тангаже и крене сразу руль не доходит до упора и не ломается
        val leftUp = (pitch * ELEVON_PITCH + yaw * ELEVON_ROLL).coerceIn(-ELEVON_MAX, ELEVON_MAX)
        val rightUp = (pitch * ELEVON_PITCH - yaw * ELEVON_ROLL).coerceIn(-ELEVON_MAX, ELEVON_MAX)
        setElevon("left_elevon", leftUp)
        setElevon("right_elevon", rightUp)

        // Руль направления на шайбах: задние кромки отклоняются в сторону поворота
        // (поток уходит влево, хвост уходит вправо, нос поворачивает влево).
        val rudder = yaw * RUDDER_DEFLECTION * (1f + 0.15f * flutter)
        setRudder("left_rudder", rudder)
        setRudder("right_rudder", rudder)
    }

    /**
     * Модель смотрит носом в -Z, шарнир элевона на передней кромке, задняя кромка в сторону +Z.
     * Положительный rotX GeckoLib поднимает точку на -Z и опускает точку на +Z, то есть задняя кромка уходит ВНИЗ.
     * Поэтому ELEVON_SIGN = -1: положительная команда «вверх» поднимает заднюю кромку.
     */
    private fun setElevon(name: String, upDeg: Float) {
        animationProcessor.getBone(name)?.rotX = ELEVON_SIGN * upDeg * Mth.DEG_TO_RAD
    }

    /**
     * Положительный rotY GeckoLib уводит точку на +Z (задняя кромка руля) в сторону +X, а у модели, смотрящей в -Z,
     * +X — правый борт. Для левого поворота задняя кромка должна уйти влево, поэтому RUDDER_SIGN = -1.
     */
    private fun setRudder(name: String, leftDeg: Float) {
        animationProcessor.getBone(name)?.rotY = RUDDER_SIGN * leftDeg * Mth.DEG_TO_RAD
    }

    /**
     * Сглаженное положение рулей для кадра: критически затухающая пружина (частота SURFACE_OMEGA рад/с) по реальному времени.
     * Без неё команда (она растёт ступенькой каждый тик) давала мгновенный скачок скорости руля при нажатии и отпускании.
     */
    private class SurfaceState(var yaw: Float, var pitch: Float) {
        private var yawV = 0f
        private var pitchV = 0f
        private var last = System.nanoTime()

        fun step(targetYaw: Float, targetPitch: Float) {
            val now = System.nanoTime()
            // Пауза: рули не доезжают до цели по реальному времени, пока игра стоит
            if (net.minecraft.client.Minecraft.getInstance().isPaused) {
                last = now
                return
            }
            val dt = ((now - last) / 1.0e9f).coerceIn(0f, 0.05f)
            last = now
            if (dt <= 0f) return
            val n = kotlin.math.ceil(dt / (1f / 120f)).toInt().coerceIn(1, 6)
            val h = dt / n
            repeat(n) {
                yawV += (SURFACE_OMEGA * SURFACE_OMEGA * (targetYaw - yaw) - 2f * SURFACE_OMEGA * yawV) * h
                yaw += yawV * h
                pitchV += (SURFACE_OMEGA * SURFACE_OMEGA * (targetPitch - pitch) - 2f * SURFACE_OMEGA * pitchV) * h
                pitch += pitchV * h
            }
        }
    }

    private val surfaceStates = java.util.WeakHashMap<WingDroneEntity, SurfaceState>()

    companion object {
        /** Частота пружины привода рулей: до 90% хода около 0,6 с. Больше - резче, но ближе к ступеньке. */
        private const val SURFACE_OMEGA = 16f
        private const val ELEVON_PITCH = 18f
        private const val ELEVON_ROLL = 16f
        private const val ELEVON_MAX = 30f
        private const val RUDDER_DEFLECTION = 30f
        private const val ELEVON_SIGN = -1f
        private const val RUDDER_SIGN = -1f
    }
}
