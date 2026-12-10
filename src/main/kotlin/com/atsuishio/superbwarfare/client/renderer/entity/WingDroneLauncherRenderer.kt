package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.model.entity.WingDroneLauncherModel
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoEntityRenderer
import software.bernie.geckolib.util.RenderUtils

class WingDroneLauncherRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneLauncherEntity>(context, WingDroneLauncherModel()) {

    /**
     * «Wing Drone» на направляющей рисуется внутри системы координат кости rail: она наклоняется и поворачивается
     * вместе с направляющей и всегда совпадает с ней по кадрам. Анимированные кости пусковой при этом не трогаются.
     */
    override fun renderRecursively(
        poseStack: PoseStack,
        animatable: WingDroneLauncherEntity,
        bone: GeoBone,
        renderType: RenderType?,
        bufferSource: MultiBufferSource,
        buffer: VertexConsumer?,
        isReRender: Boolean,
        partialTick: Float,
        packedLight: Int,
        packedOverlay: Int,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        var launcherBuffer = buffer
        if (bone.name == RAIL_BONE && animatable.hasDrone() && !com.atsuishio.superbwarfare.client.WingDroneCameraClient.isOperatorView(animatable)) {
            renderDrone(poseStack, animatable, bone, bufferSource, partialTick, packedLight, packedOverlay)
            // Рисуя аппарат, мы запросили у bufferSource другой RenderType (текстура дрона). Все такие типы делят
            // один BufferBuilder, поэтому прежний `buffer` теперь записывал бы вершины рельсы с текстурой дрона
            // (рельса «меняла текстуру»). Запрашиваем буфер пусковой заново.
            if (renderType != null) launcherBuffer = bufferSource.getBuffer(renderType)
        }
        super.renderRecursively(
            poseStack, animatable, bone, renderType, bufferSource, launcherBuffer,
            isReRender, partialTick, packedLight, packedOverlay, red, green, blue, alpha
        )
    }

    private fun renderDrone(
        poseStack: PoseStack,
        launcher: WingDroneLauncherEntity,
        railBone: GeoBone,
        bufferSource: MultiBufferSource,
        partialTick: Float,
        packedLight: Int,
        packedOverlay: Int
    ) {
        val baked = this.geoModel.getBakedModel(DRONE_MODEL) ?: return
        resetPose(baked.topLevelBones())

        // Винт крутится вокруг оси Z кости propeller, пока работает двигатель
        if (launcher.isEngineRunning()) {
            findBone(baked.topLevelBones(), PROPELLER_BONE)?.setRotZ(
                Math.toRadians(launcher.getPropellerAngle(partialTick).toDouble()).toFloat()
            )
        }

        // Сразу после установки аппарат опускается на направляющую (в пикселях модели)
        val settle = launcher.getDroneSettle(partialTick)
        val lift = (1f - settle) * (1f - settle) * DROP_HEIGHT

        poseStack.pushPose()
        RenderUtils.prepMatrixForBone(poseStack, railBone)
        poseStack.translate(DRONE_X / 16.0, (DRONE_Y + lift) / 16.0, DRONE_Z / 16.0)
        // Масштаб 0.5 вокруг центра аппарата (так же, как в его анимациях)
        poseStack.translate(0.0, DRONE_PIVOT_Y / 16.0, 0.0)
        poseStack.scale(DRONE_SCALE, DRONE_SCALE, DRONE_SCALE)
        poseStack.translate(0.0, -DRONE_PIVOT_Y / 16.0, 0.0)

        val type = RenderType.entityCutoutNoCull(DRONE_TEXTURE)
        val consumer = bufferSource.getBuffer(type)
        for (root in baked.topLevelBones()) {
            renderRecursively(
                poseStack, launcher, root, type, bufferSource, consumer,
                true, partialTick, packedLight, packedOverlay, 1f, 1f, 1f, 1f
            )
        }
        poseStack.popPose()
    }

    private fun findBone(bones: List<GeoBone>, name: String): GeoBone? {
        for (bone in bones) {
            if (bone.name == name) return bone
            findBone(bone.childBones, name)?.let { return it }
        }
        return null
    }

    /** Кости модели общие для всех её отрисовок, поэтому перед каждой рисуем аппарат в исходной позе. */
    private fun resetPose(bones: List<GeoBone>) {
        for (bone in bones) {
            bone.setRotX(0f)
            bone.setRotY(0f)
            bone.setRotZ(0f)
            bone.setPosX(0f)
            bone.setPosY(0f)
            bone.setPosZ(0f)
            bone.setScaleX(1f)
            bone.setScaleY(1f)
            bone.setScaleZ(1f)
            resetPose(bone.childBones)
        }
    }

    companion object {
        private const val RAIL_BONE = "rail"
        private const val PROPELLER_BONE = "propeller"

        private val DRONE_MODEL = loc("geo/wing_drone.geo.json")
        private val DRONE_TEXTURE = loc("textures/entity/wing_drone.png")

        /**
         * Положение аппарата в системе кости rail, в пикселях модели пусковой (1 блок = 16 пикселей).
         * Подогнано по размерам: палуба направляющей на высоте 5.6, нижняя точка аппарата после масштаба
         * 0.42 на высоте 8.64, поэтому сдвиг по Y равен -3.0. По Z аппарат сдвинут на 0.5, чтобы передний
         * узел крепления лёг на зацеп направляющей, а винт не упирался в задний упор.
         * Если аппарат висит над рельсой или врезается в неё, меняйте DRONE_Y; если съехал вдоль рельсы, DRONE_Z.
         */
        private const val DRONE_X = 0.0
        private const val DRONE_Y = -2.75
        private const val DRONE_Z = 0.5

        private const val DRONE_PIVOT_Y = 12.0
        private const val DRONE_SCALE = 0.5f
        private const val DROP_HEIGHT = 6.0f
    }
}
