package com.atsuishio.superbwarfare.entity.vehicle

import kotlin.math.sqrt

/**
 * Зоны узлов аппарата для раздельных повреждений. Чистая геометрия в осях корпуса: l - влево, u - вверх, f - вперёд,
 * в блоках от центра модели (те же оси и тот же центр, что у точек столкновения COLLISION_POINTS).
 * Хитбокс сущности заметно больше модели, поэтому луч, прошедший мимо всех зон, достаётся ближайшей: попадание не пропадает.
 */
object WingDroneHitZones {
    enum class Node { ENGINE, LEFT_WING, RIGHT_WING, ANTENNA, CAMERA, AILERON }

    private class Box(
        val node: Node,
        val l0: Double, val u0: Double, val f0: Double,
        val l1: Double, val u1: Double, val f1: Double
    )

    private val BOXES = listOf(
        // Камера: подвес под носом
        Box(Node.CAMERA, -0.2, -0.35, 0.6, 0.2, 0.05, 1.25),
        // Антенна и радиомодуль: верх носа и середина фюзеляжа
        Box(Node.ANTENNA, -0.2, 0.05, 0.6, 0.2, 0.3, 1.25),
        Box(Node.ANTENNA, -0.2, -0.2, -0.9, 0.2, 0.3, 0.6),
        // Двигатель и винт: хвост
        Box(Node.ENGINE, -0.25, -0.25, -1.55, 0.25, 0.25, -0.9),
        // Элероны: задняя кромка крыльев (по кубам left_elevon / right_elevon). Стоят раньше крыла и чуть толще его
        Box(Node.AILERON, 0.25, -0.12, -1.32, 0.75, 0.09, -1.05),
        Box(Node.AILERON, -0.75, -0.12, -1.32, -0.25, 0.09, -1.05),
        // Крыло - тонкая плоскость (иначе выстрел сбоку в фюзеляж засчитывался крылу) и высокий киль на конце
        Box(Node.LEFT_WING, 0.15, -0.1, -1.25, 0.95, 0.07, 0.35),
        Box(Node.LEFT_WING, 0.65, -0.3, -1.2, 0.95, 0.3, -0.75),
        Box(Node.RIGHT_WING, -0.95, -0.1, -1.25, -0.15, 0.07, 0.35),
        Box(Node.RIGHT_WING, -0.95, -0.3, -1.2, -0.65, 0.3, -0.75)
    )

    /** Узел, в который первым входит луч из (ol, ou, of) по направлению (dl, du, df); при промахе - ближайший к линии луча. */
    fun byRay(ol: Double, ou: Double, of: Double, dl: Double, du: Double, df: Double): Node {
        val len = sqrt(dl * dl + du * du + df * df)
        if (len < 1.0e-6) return byPoint(ol, ou, of)
        val x = dl / len
        val y = du / len
        val z = df / len
        var hit: Node? = null
        var best = Double.MAX_VALUE
        for (b in BOXES) {
            val t = entry(b, ol, ou, of, x, y, z) ?: continue
            if (t < best) {
                best = t
                hit = b.node
            }
        }
        if (hit != null) return hit
        // Элерон засчитывается только прямым попаданием: промах по зонам и взрыв его не задевают
        return BOXES.filter { it.node != Node.AILERON }.minByOrNull { b ->
            val t = ((b.l0 + b.l1) / 2 - ol) * x + ((b.u0 + b.u1) / 2 - ou) * y + ((b.f0 + b.f1) / 2 - of) * z
            distanceSqr(b, ol + x * t, ou + y * t, of + z * t)
        }!!.node
    }

    /** Узел, ближайший к точке (центр взрыва). */
    fun byPoint(l: Double, u: Double, f: Double): Node = BOXES.filter { it.node != Node.AILERON }.minByOrNull { distanceSqr(it, l, u, f) }!!.node

    private fun distanceSqr(b: Box, l: Double, u: Double, f: Double): Double {
        val dl = l - l.coerceIn(b.l0, b.l1)
        val du = u - u.coerceIn(b.u0, b.u1)
        val df = f - f.coerceIn(b.f0, b.f1)
        return dl * dl + du * du + df * df
    }

    /** Расстояние вдоль луча (вперёд или назад от начала) до входа в коробку, null при промахе. */
    private fun entry(b: Box, ol: Double, ou: Double, of: Double, x: Double, y: Double, z: Double): Double? {
        var near = -Double.MAX_VALUE
        var far = Double.MAX_VALUE
        val o = doubleArrayOf(ol, ou, of)
        val d = doubleArrayOf(x, y, z)
        val lo = doubleArrayOf(b.l0, b.u0, b.f0)
        val hi = doubleArrayOf(b.l1, b.u1, b.f1)
        for (i in 0..2) {
            if (kotlin.math.abs(d[i]) < 1.0e-9) {
                if (o[i] < lo[i] || o[i] > hi[i]) return null
                continue
            }
            val a = (lo[i] - o[i]) / d[i]
            val c = (hi[i] - o[i]) / d[i]
            near = maxOf(near, minOf(a, c))
            far = minOf(far, maxOf(a, c))
        }
        return if (near <= far) near else null
    }
}
