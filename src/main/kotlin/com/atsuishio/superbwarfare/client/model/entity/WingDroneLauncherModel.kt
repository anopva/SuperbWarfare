package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.model.GeoModel
import kotlin.math.cos
import kotlin.math.sin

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
        // Пока установка раскладывается, направляющая поднимается из почти горизонтального положения, как у миномёта
        val deployOffset = animatable.getDeployPitchOffset(partialTick)
        val extraPitch = animatable.getAimPitch(partialTick) + deployOffset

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
        var railRotX = 0f
        animationProcessor.getBone("rail")?.let {
            val base = baseRotation(it.name, it.rotX, it.rotY, it.rotZ)
            it.rotX = base[0] + PITCH_SIGN * extraPitch * Mth.DEG_TO_RAD
            it.rotY = base[1]
            it.rotZ = base[2]
            railRotX = it.rotX
        }

        // Сошки закреплены на рельсе (кость bipod едет вместе с ней), но ножки всегда стоят вертикально и достают до земли:
        // bipod_frame компенсирует наклон рельсы, а длина ножек подбирается по высоте точки крепления над землёй.
        animationProcessor.getBone("bipod_frame")?.rotX = -railRotX
        val elevation = Math.toRadians((animatable.getElevation(partialTick) + deployOffset).toDouble())
        val attachHeight = PIVOT_Y + (BIPOD_Y - PIVOT_Y) * cos(elevation) + BIPOD_ARM * sin(elevation)
        val legScale = (attachHeight / (LEG_LENGTH * cos(Math.toRadians(LEG_SPLAY)))).toFloat().coerceIn(0.3f, 4f)
        animationProcessor.getBone("leg_right_splay")?.scaleY = legScale
        animationProcessor.getBone("leg_left_splay")?.scaleY = legScale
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

        // Геометрия сошек в пикселях модели: ось рельсы (y = 5), точка крепления перекладины (y = 1.9 в системе рельсы,
        // 27.6 пикселей перед осью), длина ножки от перекладины до земли и её развал.
        private const val PIVOT_Y = 5.0
        private const val BIPOD_Y = 1.9
        private const val BIPOD_ARM = 27.6
        // Вертикальный спуск от перекладины до низа пятки в модели (пятка с поворотом по Z, без поворота по X): 1.9 - (-8.082) = 9.98.
        private const val LEG_LENGTH = 9.98
        private const val LEG_SPLAY = 16.0
    }
}
