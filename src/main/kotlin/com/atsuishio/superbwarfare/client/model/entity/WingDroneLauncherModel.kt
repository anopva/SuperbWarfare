package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.model.GeoModel

class WingDroneLauncherModel : GeoModel<WingDroneLauncherEntity>() {
    override fun getModelResource(animatable: WingDroneLauncherEntity): ResourceLocation =
        loc("geo/wing_drone_launcher.geo.json")

    override fun getTextureResource(animatable: WingDroneLauncherEntity): ResourceLocation =
        loc("textures/entity/wing_drone_launcher.png")

    override fun getAnimationResource(animatable: WingDroneLauncherEntity): ResourceLocation =
        loc("animations/wing_drone_launcher.animation.json")

    /**
     * Наведение делается кодом, а не анимациями rotate/elevate: углы меняются непрерывно.
     * rotating_platform поворачивается по горизонтали, rail поднимается по вертикали.
     */
    override fun setCustomAnimations(
        animatable: WingDroneLauncherEntity,
        instanceId: Long,
        animationState: AnimationState<WingDroneLauncherEntity>?
    ) {
        super.setCustomAnimations(animatable, instanceId, animationState)

        val partialTick = animationState?.partialTick?.toFloat() ?: 0f

        // Угол платформы относительно основания (основание повёрнуто по yRot сущности)
        val baseYaw = Mth.rotLerp(partialTick, animatable.yRotO, animatable.yRot)
        val relativeYaw = Mth.wrapDegrees(animatable.getAimYaw(partialTick) - baseYaw)
        val extraPitch = animatable.getAimPitch(partialTick)

        // Кости rotating_platform и rail не анимируются ни одной анимацией, поэтому GeckoLib их не сбрасывает.
        // Раньше угол прибавлялся к текущему значению каждый кадр и установка бесконечно крутилась
        // (ошибка округления курса в пакете сущности давала постоянную ненулевую добавку).
        // Теперь значение всегда считается заново: исходная поза кости из модели плюс угол наведения.
        animationProcessor.getBone("rotating_platform")?.let {
            val base = baseRotation(it.name, it.rotX, it.rotY, it.rotZ)
            it.rotX = base[0]
            it.rotY = base[1] + YAW_SIGN * relativeYaw * Mth.DEG_TO_RAD
            it.rotZ = base[2]
        }
        animationProcessor.getBone("rail")?.let {
            val base = baseRotation(it.name, it.rotX, it.rotY, it.rotZ)
            it.rotX = base[0] + PITCH_SIGN * extraPitch * Mth.DEG_TO_RAD
            it.rotY = base[1]
            it.rotZ = base[2]
        }
    }

    /**
     * Исходная поза кости из модели (для rail это базовый наклон 16 градусов). Запоминается при первом обращении,
     * пока кость ещё не тронута нашим кодом.
     */
    private fun baseRotation(name: String, x: Float, y: Float, z: Float): FloatArray =
        baseRotations.getOrPut(name) { floatArrayOf(x, y, z) }

    private val baseRotations = HashMap<String, FloatArray>()

    companion object {
        // Если в игре платформа крутится в обратную сторону, поменяйте YAW_SIGN на 1f.
        // Если направляющая при подъёме опускается, поменяйте PITCH_SIGN на -1f.
        private const val YAW_SIGN = -1f
        private const val PITCH_SIGN = 1f
    }
}
