package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.model.HumanoidModel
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
        floatArrayOf(2.45f, -0.88f, -0.18f, -0.95f, 0.70f), // прижатие (одно плавное: серия мелких прижатий в 3-м лице давала дрожь)
        floatArrayOf(2.7f, -0.90f, -0.18f, -1.00f, 0.70f), // фиксация
        floatArrayOf(2.95f, -1.25f, -0.15f, -1.30f, 0.65f), // отпускает и отводит руку назад
        floatArrayOf(3.4f, -1.57f, -0.10f, -1.57f, 0.50f),
    )

    private val TIMES = FloatArray(KEYS.size) { KEYS[it][0] }

    /**
     * Касательные для кубической (Эрмитовой) интерполяции по всем ключам, метод PCHIP: на внутренних ключах рука НЕ
     * останавливается (раньше между каждой парой ключей стоял smoothstep, из-за чего движение шло рывками «разгон-стоп»),
     * а на экстремумах касательная нулевая, поэтому перелётов нет. На первом и последнем ключе скорость 0 (поза покоя).
     * Индекс канала c: 0 — xRot рабочей руки, 1 — её yRot, 2 — xRot второй руки, 3 — её yRot.
     */
    private val TANGENTS: Array<FloatArray> = Array(4) { c ->
        val n = KEYS.size
        val h = FloatArray(n - 1) { TIMES[it + 1] - TIMES[it] }
        val d = FloatArray(n - 1) { (KEYS[it + 1][c + 1] - KEYS[it][c + 1]) / h[it] }
        val m = FloatArray(n)
        for (i in 1 until n - 1) {
            m[i] = if (d[i - 1] * d[i] <= 0f) {
                0f
            } else {
                val w1 = 2f * h[i] + h[i - 1]
                val w2 = h[i] + 2f * h[i - 1]
                (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])
            }
        }
        m
    }

    /** Значение канала [c] на отрезке между ключами [i - 1] и [i] в точке [k] (0..1) */
    private fun sample(c: Int, i: Int, k: Float, segment: Float): Float {
        val k2 = k * k
        val k3 = k2 * k
        val h00 = 2f * k3 - 3f * k2 + 1f
        val h10 = k3 - 2f * k2 + k
        val h01 = -2f * k3 + 3f * k2
        val h11 = k3 - k2
        return h00 * KEYS[i - 1][c + 1] + h10 * segment * TANGENTS[c][i - 1] +
                h01 * KEYS[i][c + 1] + h11 * segment * TANGENTS[c][i]
    }

    @JvmField
    val POSE: HumanoidModel.ArmPose = HumanoidModel.ArmPose.create("InterceptorReload", true) { model, entity, arm ->
        apply(model, entity, arm)
    }

    @JvmField
    val BRACE: HumanoidModel.ArmPose = HumanoidModel.ArmPose.create("InterceptorBrace", true) { model, entity, arm ->
        val held = entity.mainHandItem
        val spin = InterceptorItem.isSpinningUp(held)
        val key = if (spin) InterceptorItem.TAG_SPINUP_START else InterceptorItem.TAG_LAUNCH_TIME
        val time = (entity.level().gameTime - (held.tag?.getLong(key) ?: 0L)).toFloat() + mc.frameTime
        val brace = if (spin) (time / 40f).coerceIn(0f, 1f) else (1f - time / 12f).coerceIn(0f, 1f)
        val kick = if (spin) 0f else (1f - kotlin.math.abs(time - 2f) / 4f).coerceIn(0f, 1f)
        val right = arm == HumanoidArm.RIGHT
        val sign = if (right) 1f else -1f
        val main = if (right) model.rightArm else model.leftArm
        val support = if (right) model.leftArm else model.rightArm
        main.xRot = model.head.xRot - 1.57f + 0.065f * brace - 0.16f * kick
        main.yRot = model.head.yRot - sign * (0.10f + 0.035f * brace)
        support.xRot = main.xRot - 0.045f * brace
        support.yRot = model.head.yRot + sign * (0.50f + 0.085f * brace)
    }

    private fun apply(model: HumanoidModel<*>, entity: LivingEntity, arm: HumanoidArm) {
        val start = entity.mainHandItem.tag?.getLong(InterceptorItem.TAG_RELOAD_START) ?: return
        val time = ((entity.level().gameTime - start + mc.frameTime) / 20f).coerceIn(0f, 3.4f)

        val next = KEYS.indexOfFirst { it[0] >= time }.coerceAtLeast(1)
        val segment = TIMES[next] - TIMES[next - 1]
        val k = ((time - TIMES[next - 1]) / segment).coerceIn(0f, 1f)

        val right = arm == HumanoidArm.RIGHT
        val side = if (right) 1f else -1f
        val main = if (right) model.rightArm else model.leftArm
        val other = if (right) model.leftArm else model.rightArm
        val head = model.head

        main.xRot = sample(0, next, k, segment) + head.xRot
        main.yRot = side * sample(1, next, k, segment) + head.yRot
        other.xRot = sample(2, next, k, segment) + head.xRot
        other.yRot = side * sample(3, next, k, segment) + head.yRot
    }
}
