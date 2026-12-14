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
            val base = it.initialSnapshot
            it.rotX = base.rotX
            it.rotY = base.rotY + YAW_SIGN * relativeYaw * Mth.DEG_TO_RAD
            it.rotZ = base.rotZ
        }
        var railRotX = 0f
        animationProcessor.getBone("rail")?.let {
            val base = it.initialSnapshot
            it.rotX = base.rotX + PITCH_SIGN * extraPitch * Mth.DEG_TO_RAD
            it.rotY = base.rotY
            it.rotZ = base.rotZ
            railRotX = it.rotX
        }

        // Сошки закреплены на рельсе (кость bipod едет вместе с ней), но ножки всегда стоят вертикально и достают до земли:
        // bipod_frame компенсирует наклон рельсы, а длина ножек подбирается по высоте точки крепления над землёй.
        animationProcessor.getBone("bipod_frame")?.rotX = -railRotX
        val elevation = Math.toRadians((animatable.getElevation(partialTick) + deployOffset).toDouble())
        val attachHeight = PIVOT_Y + (BIPOD_Y - PIVOT_Y) * cos(elevation) + BIPOD_ARM * sin(elevation)
        // Раскладывание: правая ножка 0,15-0,8 с, левая 0,35-1,0 с (из сложенного положения: 70 градусов назад, без развала)
        val seconds = animatable.getDeploySeconds(partialTick)
        foldLeg("leg_right", seconds, 0.15f, 1f)
        foldLeg("leg_left", seconds, 0.35f, -1f)

        // Длина ножки подбирается так, чтобы НИЗ ПЯТКИ касался земли: пятка не масштабируется вместе с ножкой (отдельная кость,
        // чтобы оставаться плоской), поэтому её опускают вместе с концом ножки сдвигом вдоль оси развала.
        val splayRad = Math.toRadians(LEG_SPLAY)
        val legAxisY = LEG_GEO_LENGTH * cos(splayRad)
        // Каждая ножка тянется до земли под своей пяткой: на краю блока или над ямой она длиннее (getLegDropPx), на ступеньке короче
        applyLeg("leg_right", attachHeight + animatable.getLegDropPx(true), legAxisY, splayRad, 1.0)
        applyLeg("leg_left", attachHeight + animatable.getLegDropPx(false), legAxisY, splayRad, -1.0)
    }

    private fun applyLeg(name: String, height: Double, legAxisY: Double, splayRad: Double, side: Double) {
        val legScale = (1.0 + (height - FOOT_DROP) / legAxisY).toFloat().coerceIn(0.1f, MAX_LEG_SCALE)
        animationProcessor.getBone(name + "_splay")?.scaleY = legScale
        val extra = LEG_GEO_LENGTH * (legScale - 1.0)
        val footDy = (-extra * cos(splayRad)).toFloat()
        val footDx = (extra * sin(splayRad)).toFloat() * FOOT_X_SIGN * side.toFloat()
        animationProcessor.getBone(name + "_foot")?.let { it.posX = footDx; it.posY = footDy }
    }

    private fun foldLeg(name: String, seconds: Float, start: Float, side: Float) {
        val u = ((seconds - start) / LEG_UNFOLD_SECONDS).coerceIn(0f, 1f)
        val folded = 1f - u * u * u * (u * (u * 6f - 15f) + 10f)
        animationProcessor.getBone(name)?.let {
            it.rotX = -LEG_FOLD_X * folded * Mth.DEG_TO_RAD
            it.rotZ = side * LEG_FOLD_Z * folded * Mth.DEG_TO_RAD
        }
    }

    companion object {
        private const val LEG_UNFOLD_SECONDS = 0.65f
        // Предел удлинения ножки (раньше 4): до 3 блоков глубины ямы под пяткой
        private const val MAX_LEG_SCALE = 14f
        private const val LEG_FOLD_X = 70f
        private const val LEG_FOLD_Z = 16f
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
        private const val LEG_SPLAY = 16.0
        // Куб ножки leg_*_splay в geo: от оси (y = 1.9) до низа (y = -7.879) = 9.779. Пятка leg_*_foot: низ на y = -7.8, то есть
        // на 1.9 + 7.8 = 9.7 ниже перекладины (при масштабе ножки 1).
        private const val LEG_GEO_LENGTH = 9.779
        private const val FOOT_DROP = 9.7
        // Если в игре пятка при удлинении ножки уезжает внутрь, а не наружу, поменяйте на -1f.
        private const val FOOT_X_SIGN = 1f
    }
}
