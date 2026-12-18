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
    private val droneLayer = RenderType.entityTranslucent(
        com.atsuishio.superbwarfare.Mod.loc("textures/item/interceptor.png")
    )
    private var transformType: ItemDisplayContext? = null
    private var currentStack: ItemStack = ItemStack.EMPTY

    // Integrate one angle for the four first-person rotors. The release
    // starts from the actual displayed phase, including between sound buckets.
    private var rotorTime = -1.0
    private var rotorSlot = -1
    private var rotorPhase = 0.0
    private var rotorSpeed = 0.0
    private var coastSpeed = 0.0
    private var coastAge = 0.0
    private var coastDuration = 5.0
    private var powered = false

    private fun updateRotors(stack: ItemStack) {
        val player = localPlayer ?: return
        val now = InterceptorHandMotion.clientGameTime().toDouble() + com.atsuishio.superbwarfare.tools.mc.frameTime
        val elapsed = now - rotorTime
        rotorTime = now
        if (rotorSlot != player.inventory.selected || elapsed !in 0.0..5.0 || InterceptorItem.isReloading(stack)) {
            rotorSlot = player.inventory.selected
            rotorPhase = 0.0
            rotorSpeed = 0.0
            coastSpeed = 0.0
            powered = false
            return
        }
        val prev = rotorSpeed
        val tag = stack.tag
        val spin = InterceptorItem.isSpinningUp(stack)
        val launched = InterceptorItem.isLaunched(stack)
        if (spin || launched) {
            val t = if (spin) ((now - (tag?.getLong(InterceptorItem.TAG_SPINUP_START) ?: 0L)) /
                InterceptorItem.SPINUP_TICKS).coerceIn(0.0, 1.0) else 1.0
            val wanted = 0.03 + 1.54 * t * kotlin.math.sqrt(t)
            rotorSpeed = if (launched && now - (tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L) >=
                InterceptorItem.DRONE_GONE_TICKS) 0.0 else maxOf(wanted, prev - elapsed * 0.065)
            powered = true
        } else {
            if (powered) {
                coastSpeed = prev
                // Match the eight existing stop clips (in ticks) without snapping phase.
                coastDuration = when (tag?.getInt(InterceptorItem.TAG_SPINDOWN_BUCKET)) {
                    3 -> 41.4
                    4 -> 19.8
                    5 -> 38.2
                    6 -> 19.2
                    7 -> 25.6
                    8 -> 27.4
                    9 -> 26.4
                    10 -> 24.8
                    else -> 5.0 + 13.0 * coastSpeed
                }
                coastAge = 0.0
                powered = false
            }
            coastAge += elapsed
            val u = (1.0 - coastAge / coastDuration).coerceIn(0.0, 1.0)
            rotorSpeed = coastSpeed * u * u
        }
        rotorPhase = (rotorPhase + (prev + rotorSpeed) * 0.5 * elapsed) % (2.0 * Math.PI)
    }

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
        val previousType = this.transformType
        val previousStack = this.currentStack
        this.transformType = transformType
        this.currentStack = stack
        try {
            if (transformType.firstPerson()) updateRotors(stack)
            super.renderByItem(stack, transformType, poseStack, bufferIn, packedLight, packedOverlay)
        } finally {
            this.transformType = previousType
            this.currentStack = previousStack
        }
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
        // GUI uses the stack state only, never player motion or the animation clock.
        if (transformType == ItemDisplayContext.GUI) {
            if (name == "Lefthand" || name == "Righthand" || name.startsWith("blur_")) return
            val empty = currentStack.item is com.atsuishio.superbwarfare.item.misc.InterceptorLauncherItem ||
                InterceptorItem.isLaunched(currentStack)
            if ((name == "drone" || name == "status_led") && empty) return
            bone.setHidden(false)
            withInterceptorIconPose(bone) {
                val layer = if (name == "drone") droneLayer else type
                val led = name == "status_led"
                try {
                    super.renderRecursively(stack, animatable, bone, layer, buffer,
                        if (name == "drone") buffer.getBuffer(layer) else bufferIn,
                        isReRender, partialTick,
                        if (led) net.minecraft.client.renderer.LightTexture.FULL_BRIGHT else packedLightIn,
                        packedOverlayIn, if (led) 0.25f else red, green, if (led) 0.24f else blue, alpha)
                } finally {
                    if (name == "drone") buffer.getBuffer(type)
                }
            }
            return
        }
        if (name == "root") {
            InterceptorHandMotion.reset(bone)
            try {
                if (transformType?.firstPerson() == true) {
                    InterceptorHandMotion.apply(bone, transformType == ItemDisplayContext.FIRST_PERSON_LEFT_HAND,
                        currentStack.item is com.atsuishio.superbwarfare.item.misc.InterceptorLauncherItem)
                }
                super.renderRecursively(stack, animatable, bone, type, buffer, bufferIn, isReRender,
                    partialTick, packedLightIn, packedOverlayIn, red, green, blue, alpha)
            } finally {
                InterceptorHandMotion.reset(bone)
            }
            return
        }
        val isArm = name == "Lefthand" || name == "Righthand"
        bone.setHidden(isArm) // «кубик-заглушка» руки не рисуем, вместо него рисуем руку игрока
        // Дрон после выстрела не сжимается, а просто пропадает из модели, когда уже вылетел из кадра
        // (дальше он летит настоящей сущностью). При перезарядке (reload) кость снова показывается.
        if (name == "drone" && (isDroneGone(currentStack) ||
            (currentStack.item is com.atsuishio.superbwarfare.item.misc.InterceptorLauncherItem &&
                !InterceptorItem.isReloading(currentStack)))) return

        // Не первое лицо: анимация reload ведёт дрон по пути, рассчитанному на вид из глаз (снизу-справа и вверх через
        // весь кадр). В иконке хотбара он пролетал через соседние слоты, в третьем лице — сквозь тело и голову игрока.
        // Поэтому здесь дрон не летит, а появляется на пусковой на месте.
        val boneAlpha = alpha
        val ctx = transformType
        if (name.startsWith("blur_")) return
        if (ctx?.firstPerson() == true && name.endsWith("_prop") && !InterceptorItem.isReloading(currentStack)) {
            val saved = bone.rotZ
            val sign = if (name == "wing_ru_prop" || name == "wing_ld_prop") 1f else -1f
            try {
                bone.rotZ = sign * rotorPhase.toFloat()
                super.renderRecursively(stack, animatable, bone, type, buffer, bufferIn, isReRender,
                    partialTick, packedLightIn, packedOverlayIn, red, green, blue, alpha)
            } finally {
                bone.rotZ = saved
            }
            return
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
            val appear = droneAppear(
                currentStack, partialTick,
                HAND_DRONE_APPEAR_TICK,
                HAND_DRONE_APPEAR_TICKS
            )
            if (appear <= 0.001f) return
            withInterceptorIconPose(bone) {
                bone.setPosY(HAND_DRONE_DROP * (1.0f - appear))
                val scale = HAND_DRONE_START_SCALE + (1.0f - HAND_DRONE_START_SCALE) * appear
                bone.setScaleX(scale)
                bone.setScaleY(scale)
                bone.setScaleZ(scale)
                try {
                    super.renderRecursively(stack, animatable, bone, droneLayer, buffer,
                        buffer.getBuffer(droneLayer), isReRender, partialTick, packedLightIn,
                        packedOverlayIn, red, green, blue, alpha * appear)
                } finally {
                    buffer.getBuffer(type)
                }
            }
            return
        }

        // Each subtree has its own unmodified 64x64 UV layout. Restore the
        // launcher buffer before GeckoLib continues with the arm siblings.
        if (name == "drone") {
            // The drone is rigidly attached until the server confirms the launch.
            // Keep the child propeller animation, but discard any stale reload/fire offset.
            if (!InterceptorItem.isLaunched(currentStack) && !InterceptorItem.isReloading(currentStack)) {
                withInterceptorIconPose(bone) {
                    try {
                        super.renderRecursively(stack, animatable, bone, droneLayer, buffer,
                            buffer.getBuffer(droneLayer), isReRender, partialTick, packedLightIn,
                            packedOverlayIn, red, green, blue, boneAlpha)
                    } finally {
                        buffer.getBuffer(type)
                    }
                }
                return
            }
            if (boneAlpha <= 0f) return
            if (ctx?.firstPerson() == true && InterceptorItem.isLaunched(currentStack) &&
                !InterceptorItem.isReloading(currentStack)) {
                com.atsuishio.superbwarfare.client.renderer.projectile.InterceptorDeparture.capture(
                    currentStack, stack, bone)
            }
            try {
                super.renderRecursively(stack, animatable, bone, droneLayer, buffer,
                    buffer.getBuffer(droneLayer), isReRender, partialTick, packedLightIn,
                    packedOverlayIn, red, green, blue, boneAlpha)
            } finally {
                buffer.getBuffer(type)
            }
            return
        }
        val player = localPlayer
        if (player != null && isArm && transformType?.firstPerson() == true) {
            // пусковая в первом лице уменьшена display-масштабом, руки возвращаем к нормальному размеру
            // Keep the same hand-to-grip ratio on both sides. The left display
            // scales the complete assembly, including the player's hands.
            InterceptorArmScale.factor = 1.0f / InterceptorItem.FIRST_PERSON_SCALE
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

    /** Дрон уже вылетел (анимация fire: 0.2 с) и пусковая не перезаряжается: кость drone не рисуем. */
    private fun isDroneGone(stack: ItemStack): Boolean {
        if (!InterceptorItem.isLaunched(stack) || InterceptorItem.isReloading(stack)) return false
        val sinceLaunch = InterceptorHandMotion.clientGameTime() - (stack.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L)
        val tag = stack.tag ?: return true
        if (sinceLaunch !in -4L..12L) return true
        if (!tag.contains(InterceptorItem.TAG_FLIGHT_ID)) return true
        val drone = localPlayer?.level()?.getEntity(tag.getInt(InterceptorItem.TAG_FLIGHT_ID))
            as? com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
        if (drone == null) return sinceLaunch >= InterceptorItem.DRONE_GONE_TICKS
        return drone.isRemoved || drone.syncedTick > drone.getHiddenTicks()
    }

    private companion object {
        const val HAND_DRONE_START_SCALE = 0.75f
        /** Третье лицо: дрон проявляется, когда рука заносит его над пусковой (ключ 1.9 с в InterceptorReloadPose), к 2.2 с он на месте */
        const val HAND_DRONE_APPEAR_TICK = 30.0f
        /** Третье лицо: длительность проявления, тики (14 тиков = 0.7 с, до 44 тика = 2.2 с; дольше = мягче) */
        const val HAND_DRONE_APPEAR_TICKS = 14.0f
        /** Третье лицо: на сколько пикселей модели дрон опускается на пусковую во время проявления */
        const val HAND_DRONE_DROP = 5.0f
    }
}
