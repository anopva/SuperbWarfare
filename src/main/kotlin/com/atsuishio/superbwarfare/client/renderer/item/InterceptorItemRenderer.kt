package com.atsuishio.superbwarfare.client.renderer.item

import com.atsuishio.superbwarfare.client.animation.AnimationHelper
import com.atsuishio.superbwarfare.client.animation.InterceptorArmScale
import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.client.model.item.InterceptorItemModel
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.renderer.GeoItemRenderer

/** Рендер пусковой: GeckoLib-модель + руки игрока от первого лица (кости Righthand / Lefthand). */
class InterceptorItemRenderer : GeoItemRenderer<InterceptorItem>(InterceptorItemModel()) {
    private var rotor = 0f
    private var transformType: ItemDisplayContext? = null
    private var currentStack: ItemStack = ItemStack.EMPTY

    override fun getRenderType(
        animatable: InterceptorItem?,
        texture: ResourceLocation?,
        bufferSource: MultiBufferSource?,
        partialTick: Float
    ): RenderType = RenderType.entityTranslucent(getTextureLocation(animatable))

    override fun renderByItem(
        stack: ItemStack,
        transformType: ItemDisplayContext,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int
    ) {
        this.transformType = transformType
        this.currentStack = stack
        rotor = 0f
        if (transformType.firstPerson() &&
            com.atsuishio.superbwarfare.config.client.InterceptorClientConfig.BLUR.get()) {
            val now = InterceptorHandMotion.clientGameTime()
            val tag = stack.tag
            if (tag != null && InterceptorItem.isSpinningUp(stack)) {
                val t = (now - tag.getLong(InterceptorItem.TAG_SPINUP_START)).toFloat() +
                    com.atsuishio.superbwarfare.tools.mc.frameTime
                rotor = ((t - 12f) / 22f).coerceIn(0f, 1f)
            } else if (tag != null && InterceptorItem.isLaunched(stack) &&
                !InterceptorItem.isReloading(stack) &&
                now - tag.getLong(InterceptorItem.TAG_LAUNCH_TIME) in 0L until InterceptorItem.DRONE_GONE_TICKS) {
                rotor = 1f
            }
        }
        super.renderByItem(stack, transformType, poseStack, bufferIn, packedLight, packedOverlay)
    }

    override fun renderRecursively(
        stack: PoseStack,
        animatable: InterceptorItem?,
        bone: GeoBone,
        type: RenderType,
        buffer: MultiBufferSource,
        bufferIn: VertexConsumer,
        isReRender: Boolean,
        partialTick: Float,
        packedLightIn: Int,
        packedOverlayIn: Int,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        val name = bone.name
        val isArm = name == "Lefthand" || name == "Righthand"
        bone.setHidden(isArm) // «кубик-заглушка» руки не рисуем, вместо него рисуем руку игрока
        // Дрон после выстрела не сжимается, а просто пропадает из модели, когда уже вылетел из кадра
        // (дальше он летит настоящей сущностью). При перезарядке (reload) кость снова показывается.
        if (name == "drone") bone.setHidden(isDroneGone(currentStack))

        // Не первое лицо: анимация reload ведёт дрон по пути, рассчитанному на вид из глаз (снизу-справа и вверх через
        // весь кадр). В иконке хотбара он пролетал через соседние слоты, в третьем лице — сквозь тело и голову игрока.
        // Поэтому здесь дрон не летит, а появляется на пусковой на месте.
        var boneAlpha = alpha
        val ctx = transformType
        if (name.startsWith("blur_")) {
            if (rotor <= 0f) return
            boneAlpha *= 0.39f * rotor
        } else if (rotor > 0f && name.endsWith("_prop")) {
            boneAlpha *= 1f - 0.74f * rotor
        }
        if (name == "status_led") {
            val loading = InterceptorItem.isReloading(currentStack)
            val spin = InterceptorItem.isSpinningUp(currentStack)
            val empty = currentStack.item is com.atsuishio.superbwarfare.item.misc.InterceptorLauncherItem ||
                InterceptorItem.isLaunched(currentStack)
            if (empty && !loading) return
            val amber = spin || loading
            val pulse = if (spin && InterceptorHandMotion.clientGameTime() % 6L < 3L) 0.62f else 1f
            super.renderRecursively(stack, animatable, bone, type, buffer, bufferIn, isReRender, partialTick,
                net.minecraft.client.renderer.LightTexture.FULL_BRIGHT, packedOverlayIn,
                if (amber) pulse else 0.25f, if (amber) 0.72f * pulse else 1f, 0.24f, boneAlpha)
            return
        }
        if (name == "drone" && ctx != null && !ctx.firstPerson() && InterceptorItem.isReloading(currentStack)) {
            val gui = ctx == ItemDisplayContext.GUI
            val appear = droneAppear(
                currentStack, partialTick,
                if (gui) GUI_DRONE_APPEAR_TICK else HAND_DRONE_APPEAR_TICK,
                if (gui) GUI_DRONE_APPEAR_TICKS else HAND_DRONE_APPEAR_TICKS
            )
            if (appear <= 0.001f) {
                bone.setHidden(true)
            } else {
                bone.setHidden(false)
                bone.setRotX(0f)
                bone.setRotY(0f)
                bone.setRotZ(0f)
                bone.setPosX(0f)
                // в третьем лице дрон слегка опускается на пусковую сверху — под такт движению руки («заносит» -> «опускает»)
                bone.setPosY(if (gui) 0f else HAND_DRONE_DROP * (1.0f - appear))
                bone.setPosZ(0f)
                val scale = GUI_DRONE_START_SCALE + (1.0f - GUI_DRONE_START_SCALE) * appear
                bone.setScaleX(scale)
                bone.setScaleY(scale)
                bone.setScaleZ(scale)
                boneAlpha = alpha * appear
            }
        }

        val player = localPlayer
        if (player != null && isArm && transformType?.firstPerson() == true) {
            // пусковая в первом лице уменьшена display-масштабом, руки возвращаем к нормальному размеру
            InterceptorArmScale.factor = armScaleCompensation(transformType)
            try {
                AnimationHelper.renderArms(player, this.renderPerspective, stack, name, bone, buffer, type, packedLightIn, false)
            } finally {
                InterceptorArmScale.factor = 1.0f
            }
        }
        super.renderRecursively(
            stack, animatable, bone, type, buffer, bufferIn, isReRender, partialTick,
            packedLightIn, packedOverlayIn, red, green, blue, boneAlpha
        )
    }

    /**
     * Прогресс появления дрона вне первого лица во время перезарядки: 0 — его ещё нет, 1 — полностью виден.
     * Начинается на тике [startTick] перезарядки и длится [durationTicks] с плавным замедлением к концу
     * (ease-out cubic): смена быстрая, но не резкая.
     */
    private fun droneAppear(stack: ItemStack, partialTick: Float, startTick: Float, durationTicks: Float): Float {
        val start = stack.tag?.getLong(InterceptorItem.TAG_RELOAD_START) ?: return 1.0f
        val elapsed = InterceptorHandMotion.clientGameTime() - start + partialTick
        val t = ((elapsed - startTick) / durationTicks).coerceIn(0.0f, 1.0f)
        val inv = 1.0f - t
        return 1.0f - inv * inv * inv
    }

    /** Обратный множитель к display-масштабу пусковой в первом лице (см. InterceptorItem.FIRST_PERSON_SCALE) */
    private fun armScaleCompensation(context: ItemDisplayContext?): Float {
        val scale = when (context) {
            ItemDisplayContext.FIRST_PERSON_LEFT_HAND -> InterceptorItem.FIRST_PERSON_SCALE * InterceptorItem.FIRST_PERSON_LEFT_FACTOR
            else -> InterceptorItem.FIRST_PERSON_SCALE
        }
        return 1.0f / scale
    }

    /** Дрон уже вылетел (анимация fire: 0.2 с) и пусковая не перезаряжается: кость drone не рисуем. */
    private fun isDroneGone(stack: ItemStack): Boolean {
        if (!InterceptorItem.isLaunched(stack) || InterceptorItem.isReloading(stack)) return false
        val sinceLaunch = InterceptorHandMotion.clientGameTime() - (stack.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L)
        return sinceLaunch >= InterceptorItem.DRONE_GONE_TICKS
    }

    private companion object {
        /** Иконка (хотбар/инвентарь): тик перезарядки, с которого дрон начинает проявляться (0 — сразу со старта перезарядки) */
        const val GUI_DRONE_APPEAR_TICK = 11.0f
        /** Иконка: длительность проявления дрона, тики (6 тиков = 0.3 с) */
        const val GUI_DRONE_APPEAR_TICKS = 6.0f
        /** Масштаб дрона в начале проявления (растёт до 1.0) */
        const val GUI_DRONE_START_SCALE = 0.75f
        /** Третье лицо: дрон проявляется, когда рука заносит его над пусковой (ключ 1.9 с в InterceptorReloadPose), к 2.2 с он на месте */
        const val HAND_DRONE_APPEAR_TICK = 30.0f
        /** Третье лицо: длительность проявления, тики (14 тиков = 0.7 с, до 44 тика = 2.2 с; дольше = мягче) */
        const val HAND_DRONE_APPEAR_TICKS = 14.0f
        /** Третье лицо: на сколько пикселей модели дрон опускается на пусковую во время проявления */
        const val HAND_DRONE_DROP = 5.0f
    }
}
