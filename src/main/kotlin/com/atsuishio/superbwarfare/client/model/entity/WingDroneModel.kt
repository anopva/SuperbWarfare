package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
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
        // При падении крен задаёт анимация crash (кувырок), поэтому его не перезаписываем
        if (!crashing) {
            animationProcessor.getBone("geran")?.rotZ = animatable.getBank(partial) * Mth.DEG_TO_RAD
        }

        // Подвес камеры: углы относительно корпуса (yaw вправо, pitch вниз), как у башни и ствола в остальных моделях мода
        animationProcessor.getBone("camera_yaw")?.rotY = animatable.getGimbalYaw(partial) * Mth.DEG_TO_RAD
        animationProcessor.getBone("camera_pitch")?.rotX = animatable.getGimbalPitch(partial) * Mth.DEG_TO_RAD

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
     * Положительный поворот по X в GeckoLib опускает нос (как pitch в Minecraft), значит задняя кромка уходит вверх.
     * Если в игре элевоны ходят в обратную сторону, поменяйте ELEVON_SIGN на -1f.
     */
    private fun setElevon(name: String, upDeg: Float) {
        animationProcessor.getBone(name)?.rotX = ELEVON_SIGN * upDeg * Mth.DEG_TO_RAD
    }

    /**
     * Положительный поворот по Y в GeckoLib поворачивает нос вправо (как yaw в Minecraft), значит задняя кромка
     * уходит влево. Для поворота влево нужен именно он. Если руль ходит наоборот, поменяйте RUDDER_SIGN на -1f.
     */
    private fun setRudder(name: String, leftDeg: Float) {
        animationProcessor.getBone(name)?.rotY = RUDDER_SIGN * leftDeg * Mth.DEG_TO_RAD
    }

    companion object {
        private const val ELEVON_PITCH = 16f
        private const val ELEVON_ROLL = 14f
        private const val RUDDER_DEFLECTION = 24f
        private const val ELEVON_SIGN = 1f
        private const val RUDDER_SIGN = 1f
    }
}
