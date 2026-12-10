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

        animationProcessor.getBone("rotating_platform")?.let {
            it.rotY = it.rotY + YAW_SIGN * relativeYaw * Mth.DEG_TO_RAD
        }
        animationProcessor.getBone("rail")?.let {
            it.rotX = it.rotX + PITCH_SIGN * extraPitch * Mth.DEG_TO_RAD
        }
    }

    companion object {
        // Если в игре платформа крутится в обратную сторону, поменяйте YAW_SIGN на 1f.
        // Если направляющая при подъёме опускается, поменяйте PITCH_SIGN на -1f.
        private const val YAW_SIGN = -1f
        private const val PITCH_SIGN = 1f
    }
}
