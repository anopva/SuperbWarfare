package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.model.HumanoidModel
import net.minecraft.util.Mth
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.LivingEntity

/** Перезарядка перехватчика в третьем лице: руки по ключам, синхронно с animation.interceptor.reload */
object InterceptorReloadPose {
    // время (с), затем xRot, yRot рабочей руки и xRot, yRot второй руки (радианы, для правши).
    // Первый и последний ключи совпадают с BOW_AND_ARROW, поэтому поза не прыгает.
    private val KEYS = arrayOf(
        floatArrayOf(0.0f, -1.57f, -0.10f, -1.57f, 0.50f),
        floatArrayOf(0.25f, -1.20f, -0.20f, -1.70f, 0.25f), // левая рука отпускает пусковую, правая чуть опускает её
        floatArrayOf(0.6f, -1.05f, -0.25f, -1.90f, 0.35f), // рука тянется к инвентарю и берёт дрон
        floatArrayOf(1.45f, -1.05f, -0.25f, -1.55f, 0.55f), // поднимает дрон сбоку
        floatArrayOf(1.9f, -1.05f, -0.22f, -1.30f, 0.72f), // заносит над пусковой
        floatArrayOf(2.2f, -0.95f, -0.20f, -1.10f, 0.72f), // плавно опускает дрон на пусковую
        floatArrayOf(2.35f, -0.88f, -0.18f, -0.95f, 0.70f), // первое прижатие
        floatArrayOf(2.45f, -0.95f, -0.19f, -1.05f, 0.70f),
        floatArrayOf(2.58f, -0.85f, -0.18f, -0.92f, 0.70f), // второе, сильное прижатие — фиксация
        floatArrayOf(2.7f, -0.88f, -0.18f, -0.95f, 0.70f),
        floatArrayOf(2.95f, -1.25f, -0.15f, -1.30f, 0.65f), // отпускает и отводит руку назад
        floatArrayOf(3.4f, -1.57f, -0.10f, -1.57f, 0.50f),
    )

    @JvmField
    val POSE: HumanoidModel.ArmPose = HumanoidModel.ArmPose.create("InterceptorReload", true) { model, entity, arm ->
        apply(model, entity, arm)
    }

    private fun apply(model: HumanoidModel<*>, entity: LivingEntity, arm: HumanoidArm) {
        val start = entity.mainHandItem.tag?.getLong(InterceptorItem.TAG_RELOAD_START) ?: return
        val time = ((entity.level().gameTime - start + mc.frameTime) / 20f).coerceIn(0f, 3.4f)

        val next = KEYS.indexOfFirst { it[0] >= time }.coerceAtLeast(1)
        val a = KEYS[next - 1]
        val b = KEYS[next]
        var k = ((time - a[0]) / (b[0] - a[0])).coerceIn(0f, 1f)
        k = k * k * (3f - 2f * k)

        val right = arm == HumanoidArm.RIGHT
        val side = if (right) 1f else -1f
        val main = if (right) model.rightArm else model.leftArm
        val other = if (right) model.leftArm else model.rightArm
        val head = model.head

        main.xRot = Mth.lerp(k, a[1], b[1]) + head.xRot
        main.yRot = side * Mth.lerp(k, a[2], b[2]) + head.yRot
        other.xRot = Mth.lerp(k, a[3], b[3]) + head.xRot
        other.yRot = side * Mth.lerp(k, a[4], b[4]) + head.yRot
    }
}
