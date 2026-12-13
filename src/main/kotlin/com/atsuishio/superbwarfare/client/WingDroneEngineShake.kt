package com.atsuishio.superbwarfare.client

import kotlin.math.max
import kotlin.math.sin

/**
 * Дрожание двигателя «Wing Drone» (кость engine в geo, плюс винт, который сидит на его валу).
 * Считается кодом, а не анимацией: размах зависит от оборотов, а неровная работа (запуск, остановка, повреждение)
 * добавляет резкие рывки. Один и тот же расчёт используют аппарат в полёте и аппарат на рельсе пусковой.
 *
 * Двигатель оппозитный, поэтому сильнее всего он качается вокруг оси коленвала (Z модели), а по осям X и Y
 * смещается слабее. Значения в пикселях модели (16 = 1 блок) и в радианах.
 */
object WingDroneEngineShake {
    /** Результат последнего вызова [compute]: смещение X, Y, Z (пиксели) и поворот X, Y, Z (радианы). Рендер идёт в одном потоке. */
    @JvmField
    val result = FloatArray(6)

    private const val POS_X = 0.32f
    private const val POS_Y = 0.38f
    private const val POS_Z = 0.12f
    private const val ROT_X = 0.010f
    private const val ROT_Y = 0.008f
    /** Крен вокруг коленвала: около 1,3 градуса при полном размахе. */
    private const val ROT_Z = 0.023f

    /** Дополнительный множитель в рывке: при неровной работе размах кратковременно вырастает до 1 + ROUGH_BURST. */
    private const val ROUGH_BURST = 0.8f

    /**
     * @param intensity 0..1: обороты (0 - двигатель стоит, 1 - полные обороты)
     * @param rough 0..1: неровность работы (0 - ровно, 1 - сбои и рывки)
     * @param time время в тиках с дробной частью (tickCount + partialTick)
     */
    @JvmStatic
    fun compute(intensity: Float, rough: Float, time: Float) {
        val out = result
        if (intensity <= 0.001f) {
            out.fill(0f)
            return
        }
        val t = time
        // Рывки: нерегулярные всплески, которых больше при неровной работе
        val burst = max(0f, sin(t * 0.37f) * sin(t * 0.91f + 2.0f))
        val amp = intensity * (1f + rough * ROUGH_BURST * burst) * (1f + 0.35f * rough)
        // Несколько несоизмеримых частот (рад/тик). Не выше ~3: на 60 кадрах это 1 рад за кадр, иначе волна «прыгает» между кадрами (шум)
        out[0] = amp * POS_X * wave(t, 1.6f, 2.7f, 0.0f)
        out[1] = amp * POS_Y * wave(t, 1.9f, 3.0f, 1.3f)
        out[2] = amp * POS_Z * wave(t, 1.5f, 2.4f, 2.1f)
        out[3] = amp * ROT_X * wave(t, 1.8f, 2.6f, 0.7f)
        out[4] = amp * ROT_Y * wave(t, 2.1f, 3.1f, 1.9f)
        out[5] = amp * ROT_Z * wave(t, 1.7f, 2.9f, 2.8f)
    }

    private fun wave(t: Float, f1: Float, f2: Float, phase: Float): Float =
        0.6f * sin(t * f1 + phase) + 0.4f * sin(t * f2 + phase * 1.7f)
}
