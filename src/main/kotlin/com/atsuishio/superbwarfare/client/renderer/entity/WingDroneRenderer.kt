package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.WingDroneCameraClient
import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.model.entity.WingDroneModel
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import org.joml.Matrix4f
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoEntityRenderer

/**
 * Wing Drone body rendering follows the original FPV Drone renderer:
 * apply body yaw, pitch and roll to the pose stack, then always render the
 * main aircraft model. The onboard-camera view must not hide the aircraft.
 */
class WingDroneRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneEntity>(context, WingDroneModel()) {

    // Текстура непрозрачная, а кубы модели замкнуты. Прежний entityTranslucent рисует и обратные грани (NO_CULL),
    // поэтому из бортовой камеры, стоящей внутри корпуса, было видно модель изнутри. entityCutout отсекает обратные
    // грани: изнутри корпус невидим, снаружи выглядит как обычное твёрдое тело.
    override fun getRenderType(
        animatable: WingDroneEntity,
        texture: ResourceLocation?,
        bufferSource: MultiBufferSource?,
        partialTick: Float
    ): RenderType = RenderType.entityCutout(getTextureLocation(animatable))

    /**
     * Из бортовой камеры (вид оператора от первого лица) корпус-фюзеляж не рисуется: камера стоит вплотную под ним, а он собран
     * из множества перекрывающихся кубов, и изнутри / при срезе ближней плоскостью видна «пустая» начинка. Подвес, крылья,
     * двигатель и винт остаются, снаружи (F5, другие игроки) модель рисуется целиком.
     */
    private var hideBodyCubes = false

    override fun renderCubesOfBone(
        poseStack: PoseStack,
        bone: GeoBone,
        buffer: VertexConsumer,
        packedLight: Int,
        packedOverlay: Int,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        if (hideBodyCubes && bone.name == "body") return
        super.renderCubesOfBone(poseStack, bone, buffer, packedLight, packedOverlay, red, green, blue, alpha)
    }

    override fun render(
        entity: WingDroneEntity,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        hideBodyCubes = WingDroneCameraClient.isOperatorView(entity)
        poseStack.pushPose()
        // Начало координат сущности (до масштаба и поворотов): от него снимаем положение трубы для дыма
        baseMatrix = Matrix4f(poseStack.last().pose())
        // Increase the complete aircraft model from 5.0 to 6.0 (1.2x).
        // Apply scale before body rotations so the model grows uniformly around its origin.
        // Модель поворачивается вокруг своего центра (0,9 блока над началом сущности), а не вокруг ног: раньше при крене и тангаже
        // центр модели уходил в сторону дугой радиусом 0,9, и в третьем лице аппарат «выезжал» с прицела. Сначала поднимаем начало
        // координат в центр, после поворотов опускаем обратно (в единицах модели: 0,9 / 1,2 = 0,75 блока, как пивот geran).
        val launch = WingDroneCameraClient.launchOffset(
            entity.getEntityData().get(WingDroneEntity.FLIGHT_TICKS), partialTicks,
            Mth.rotLerp(partialTicks, entity.yRotO, entity.yRot), Mth.lerp(partialTicks, entity.xRotO, entity.xRot)
        )
        poseStack.translate(launch.x, launch.y, launch.z)
        poseStack.translate(0.0, WingDroneCameraClient.MODEL_CENTER_Y, 0.0)
        poseStack.scale(MODEL_SCALE, MODEL_SCALE, MODEL_SCALE)
        // Same transform order and signs as DroneRenderer in Superb Warfare 0.8.9.2.
        poseStack.mulPose(Axis.YP.rotationDegrees(-Mth.rotLerp(partialTicks, entity.yRotO, entity.yRot)))
        poseStack.mulPose(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, entity.xRotO, entity.xRot)))
        poseStack.mulPose(Axis.ZP.rotationDegrees(entity.getBank(partialTicks)))
        poseStack.translate(0.0, -WingDroneCameraClient.MODEL_CENTER_Y / MODEL_SCALE, 0.0)
        super.render(entity, entityYaw, partialTicks, poseStack, buffer, packedLight)
        poseStack.popPose()
    }

    private var baseMatrix = Matrix4f()

    /**
     * Дым вылетает из того места, где труба реально нарисована: перед отрисовкой винта (его родитель уже применён:
     * масштаб, крен, тангаж) снимаем положение среза трубы в мире относительно сущности.
     */
    override fun renderRecursively(
        poseStack: PoseStack,
        animatable: WingDroneEntity,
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
        // Масштаб корня модели 0.5 задан и в анимациях, но у только что появившегося аппарата GeckoLib 6 тиков плавно
        // переходит к первой анимации из исходной позы (масштаб 1): при сходе с пусковой модель на 0,3 с становилась
        // вдвое крупнее, «прыгала» и проезжала частями перед бортовой камерой. Поэтому ставим масштаб прямо перед отрисовкой.
        if (bone.name == "geran") {
            bone.scaleX = ROOT_BONE_SCALE
            bone.scaleY = ROOT_BONE_SCALE
            bone.scaleZ = ROOT_BONE_SCALE
        }
        if (bone.name == "propeller" && !isReRender) {
            val (offset, back) = WingDroneExhaustClient.captureTube(baseMatrix, poseStack.last().pose())
            animatable.setRenderedExhaust(offset, back)
            animatable.emitExhaustFromRender(partialTick)
        }
        super.renderRecursively(
            poseStack, animatable, bone, renderType, bufferSource, buffer,
            isReRender, partialTick, packedLight, packedOverlay, red, green, blue, alpha
        )
    }

    init {
        shadowRadius = 0.66f
    }

    companion object {
        private const val MODEL_SCALE = 1.2f
        /** То же значение, что "scale" кости geran в wing_drone.animation.json. */
        private const val ROOT_BONE_SCALE = 0.5f
    }
}
