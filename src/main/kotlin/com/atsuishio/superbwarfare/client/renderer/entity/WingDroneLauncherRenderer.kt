package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.WingDroneCameraClient
import com.atsuishio.superbwarfare.client.WingDroneEngineShake
import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.model.entity.WingDroneLauncherModel
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.util.Mth
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import org.joml.Matrix4f
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoEntityRenderer
import software.bernie.geckolib.util.RenderUtils

class WingDroneLauncherRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneLauncherEntity>(context, WingDroneLauncherModel()) {

    /** Матрица начала координат пусковой в начале отрисовки: от неё снимаем положение трубы аппарата для дыма. */
    private var baseMatrix = Matrix4f()

    /** Рисуется ли сейчас аппарат на рельсе и нужно ли скрыть его фюзеляж (вид из бортовой камеры): см. WingDroneRenderer. */
    private var hideDroneBody = false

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
        if (hideDroneBody && bone.name == "body") return
        super.renderCubesOfBone(poseStack, bone, buffer, packedLight, packedOverlay, red, green, blue, alpha)
    }

    override fun render(
        entity: WingDroneLauncherEntity,
        entityYaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int
    ) {
        baseMatrix = Matrix4f(poseStack.last().pose())
        // GeoEntityRenderer не поворачивает модель несвязанной с живыми существами сущности по yRot (поэтому у дронов и миномёта
        // в Superb Warfare поворот по курсу добавлен вручную: -yaw, у миномёта -yaw + 180). Без него основание всегда
        // смотрело в одну сторону мира, а платформа считалась относительно yRot и наводилась зеркально/не туда, куда смотрит игрок.
        // baseMatrix снят до поворота: смещение трубы для дыма считается в мировых осях.
        poseStack.pushPose()
        // Вибрация от двигателя: амплитуда пропорциональна оборотам, поэтому без скачков при запуске и остановке
        val power = entity.getPropellerSpeedFraction(partialTick)
        if (power > 0f) {
            val t = entity.tickCount + partialTick
            poseStack.translate(
                (power * VIBRATION_POS * Mth.sin(t * 2.3f)).toDouble(),
                (power * VIBRATION_POS * Mth.sin(t * 2.9f + 1.3f)).toDouble(),
                (power * VIBRATION_POS * Mth.sin(t * 1.9f + 2.1f)).toDouble()
            )
        }
        poseStack.mulPose(Axis.YP.rotationDegrees(-Mth.rotLerp(partialTick, entity.yRotO, entity.yRot)))
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight)
        poseStack.popPose()
    }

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
        if (bone.name == RAIL_BONE && animatable.hasDrone()) {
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

        // Винт крутится вокруг оси Z кости propeller, пока работает двигатель, и выбегает по инерции после остановки;
        // угол остаётся тем, где винт встал (а не сбрасывается в 0)
        val propeller = findBone(baked.topLevelBones(), PROPELLER_BONE)
        propeller?.setRotZ(Math.toRadians(launcher.getPropellerAngle(partialTick).toDouble()).toFloat())
        if (launcher.isEngineRunning()) {

            // Двигатель дрожит и сильнее, и неровнее, пока раскручивается (запуск), потом выравнивается по оборотам
            val spin = launcher.getEngineSpin(partialTick)
            val rpm = WingDroneLauncherEntity.propellerSpeedFactor(launcher.getRailPower())
            WingDroneEngineShake.compute(
                intensity = spin * (0.45f + 0.55f * rpm),
                rough = 1f - spin,
                time = launcher.tickCount + partialTick
            )
            val shake = WingDroneEngineShake.result
            findBone(baked.topLevelBones(), ENGINE_BONE)?.let {
                it.setPosX(shake[0]); it.setPosY(shake[1]); it.setPosZ(shake[2])
                it.setRotX(shake[3]); it.setRotY(shake[4]); it.setRotZ(shake[5])
            }
            propeller?.let {
                it.setPosX(shake[0]); it.setPosY(shake[1]); it.setPosZ(shake[2])
                it.setRotX(shake[3]); it.setRotY(shake[4])
            }
        }

        // Анимация насаживания: без «пульсаций» и остановок, все фазы монотонные и плавные (smootherstep: нулевая
        // скорость и ускорение на концах), а рост и спуск перекрываются, поэтому движение непрерывно:
        // 1) аппарат над рельсой плавно вырастает из нуля (первая половина),
        // 2) со второй четверти он так же плавно опускается на упоры рельсы, к концу всё замирает.
        val settle = launcher.getDroneSettle(partialTick)
        val grow = smootherStep(settle / GROW_END)
        if (grow <= MIN_GROW) return
        val lift = (1f - smootherStep((settle - DESCENT_START) / (1f - DESCENT_START))) * DROP_HEIGHT

        poseStack.pushPose()
        RenderUtils.prepMatrixForBone(poseStack, railBone)
        poseStack.translate(DRONE_X / 16.0, (DRONE_Y + lift) / 16.0, DRONE_Z / 16.0)
        // Масштаб 0.6 вокруг центра аппарата: модель увеличена на 20% вместе с БПЛА
        poseStack.translate(0.0, DRONE_PIVOT_Y / 16.0, 0.0)
        poseStack.scale(DRONE_SCALE, DRONE_SCALE, DRONE_SCALE)
        poseStack.translate(0.0, -DRONE_PIVOT_Y / 16.0, 0.0)
        // Рост при появлении идёт вокруг точки крюков (там аппарат садится на упоры); при grow = 1 это ничего не меняет
        poseStack.translate(0.0, GROW_PIVOT_Y / 16.0, GROW_PIVOT_Z / 16.0)
        poseStack.scale(grow, grow, grow)
        poseStack.translate(0.0, -GROW_PIVOT_Y / 16.0, -GROW_PIVOT_Z / 16.0)

        // Положение трубы там, где она нарисована (с учётом поворота платформы, наклона рельсы и масштаба)
        if (settle >= 1f) {
            val (offset, back) = WingDroneExhaustClient.captureTube(baseMatrix, poseStack.last().pose())
            launcher.setRenderedExhaust(offset, back)
            launcher.emitExhaustFromRender(partialTick)
        }

        // С отсечением обратных граней (как у летящего аппарата): прежний NoCull показывал модель изнутри
        val type = RenderType.entityCutout(DRONE_TEXTURE)
        val consumer = bufferSource.getBuffer(type)
        hideDroneBody = WingDroneCameraClient.isOperatorViewOnRail(launcher)
        for (root in baked.topLevelBones()) {
            renderRecursively(
                poseStack, launcher, root, type, bufferSource, consumer,
                true, partialTick, packedLight, packedOverlay, 1f, 1f, 1f, 1f
            )
        }
        hideDroneBody = false
        poseStack.popPose()
    }

    /** Плавная ступенька 0..1 с нулевой скоростью и ускорением на концах (smootherstep). */
    private fun smootherStep(x: Float): Float {
        val v = x.coerceIn(0f, 1f)
        return v * v * v * (v * (v * 6f - 15f) + 10f)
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
        /** Размах вибрации установки на полных оборотах, блоков. */
        private const val VIBRATION_POS = 0.0035f
        private const val PROPELLER_BONE = "propeller"
        private const val ENGINE_BONE = "engine"

        private val DRONE_MODEL = loc("geo/wing_drone.geo.json")
        private val DRONE_TEXTURE = loc("textures/entity/wing_drone.png")

        /**
         * Положение аппарата в системе кости rail, в пикселях модели пусковой (1 блок = 16 пикселей).
         * Пересчитано под масштаб 0.6 (Stage 40 увеличил его с 0.5, а позицию тогда не пересчитали, и аппарат
         * «повисал»: задняя часть с винтом уходила за упор рельсы, крюки не попадали на упоры).
         * По Y: нижние штифты крюков (y 7.7 в модели аппарата) садятся на площадку упоров рельсы (верх на 6.1):
         * посадка ровно на 6.1 дала бы DRONE_Y = -3.3, но тогда лопасти проходят сквозь рельсу; аппарат и упоры подняты на 2.5: DRONE_Y = -0.8.
         * По Z: винт (задний край модели z 38.4) останавливается перед задним упором рельсы (z 16.8):
         * DRONE_Z = 0.6 - 0.6 * 38.4 = -22.44; крюки (z -4..0 и 10..14) ложатся на упоры, смещённые в геометрии рельсы
         * (кость drone_mount: z -24.7 и -16.2; в модели до этапа 102 ось была на 16 пикселей дальше, и значения были -6.4, -8.7 и -0.2).
         * Нос аппарата чуть выступает за переднюю кромку рельсы.
         * Если аппарат висит над рельсой или врезается в неё, меняйте DRONE_Y; если съехал вдоль рельсы, DRONE_Z.
         * При смене этих чисел меняйте вместе с ними DRONE_REL_Y и DRONE_REL_F в WingDroneLauncherEntity.
         */
        private const val DRONE_X = 0.0
        private const val DRONE_Y = -0.8
        private const val DRONE_Z = -22.4

        private const val DRONE_PIVOT_Y = 12.0
        private const val DRONE_SCALE = 0.6f
        /** Высота (в пикселях модели пусковой), с которой аппарат плавно опускается на упоры рельсы. */
        private const val DROP_HEIGHT = 8.0f

        // Фазы анимации насаживания (доли DRONE_SETTLE_TICKS): рост 0..GROW_END, спуск DESCENT_START..1 (перекрываются).
        private const val GROW_END = 0.55f
        private const val DESCENT_START = 0.2f
        /** Точка роста при появлении: крюки аппарата (в пикселях модели аппарата). */
        private const val GROW_PIVOT_Y = 7.7
        private const val GROW_PIVOT_Z = 5.0
        /** Ниже этого масштаба аппарат не рисуется (нулевой масштаб ломает матрицу нормалей). */
        private const val MIN_GROW = 0.01f
    }
}
