package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.client.WingDroneCameraClient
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
        if (crashing) {
            // Управления нет: поверхности болтаются потоком
            val t = animatable.tickCount + partial
            yaw = sin(t * 0.9f)
            pitch = sin(t * 1.3f + 1f)
            flutter = 1f
        }

        // Элевон (бесхвостка): нос вверх, обе задние кромки вверх. Крен: левая кромка вверх и правая вниз при левом повороте.
        // Положительное значение здесь = задняя кромка вверх.
        val leftUp = pitch * ELEVON_PITCH + yaw * ELEVON_ROLL
        val rightUp = pitch * ELEVON_PITCH - yaw * ELEVON_ROLL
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

    companion object {
        private const val ELEVON_PITCH = 16f
        private const val ELEVON_ROLL = 14f
        private const val RUDDER_DEFLECTION = 24f
        private const val ELEVON_SIGN = -1f
        private const val RUDDER_SIGN = -1f
    }
}
