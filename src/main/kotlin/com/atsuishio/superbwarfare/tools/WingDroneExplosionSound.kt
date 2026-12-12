package com.atsuishio.superbwarfare.tools

import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.phys.Vec3
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Звук взрыва «Wing Drone», который растёт вместе с мощностью взрыва.
 *
 * Мощность ([power]) считается в «блоках радиуса»: радиус из конфига, слегка скорректированный уроном.
 * При настройках по умолчанию (радиус 5, урон 80) мощность = 5, и звук ровно такой же, как у ракеты РПГ
 * (набор «средний»: 4 / 16 / 32, высота тона 1.0).
 *
 * Звук собран из трёх семейств слоёв (обычный -> huge -> epic), у каждого есть близкий, дальний и очень дальний звук.
 * Ступеней нет: громкости слоёв линейно интерполируются между опорными точками мощности (опорные значения взяты
 * из таблицы [ParticleTool], которую использует мод), а семейства перекрещиваются через smoothstep.
 * Кроме того, чем мощнее взрыв, тем ниже тон (ниже и тяжелее, «свирепее»), а при слабом взрыве тон чуть выше.
 */
object WingDroneExplosionSound {

    /** Опорная точка: при мощности [power] слои играют с громкостью (она же дальность слышимости) close/far/veryFar. */
    private class Anchor(val power: Float, val close: Float, val far: Float, val veryFar: Float)

    /** Обычные звуки взрыва: слабый -> средний (как у РПГ при power = 5) -> нарастание к большим. */
    private val REGULAR = arrayOf(
        Anchor(0f, 1f, 4f, 16f),
        Anchor(3f, 2f, 8f, 32f),
        Anchor(5f, 4f, 16f, 32f),
        Anchor(8f, 5f, 18f, 40f),
    )

    /** Тяжёлые звуки (huge): вступают с ~5.5 и полностью берут слово к ~10. */
    private val HUGE = arrayOf(
        Anchor(5.5f, 4f, 14f, 40f),
        Anchor(8.5f, 6f, 20f, 64f),
        Anchor(15f, 8f, 24f, 128f),
        Anchor(25f, 12f, 32f, 192f),
        Anchor(50f, 16f, 40f, 256f),
    )

    /** Эпические звуки (epic): вступают с ~22 и полностью берут слово к ~32. */
    private val EPIC = arrayOf(
        Anchor(22f, 14f, 28f, 100f),
        Anchor(35f, 24f, 38f, 132f),
        Anchor(50f, 30f, 44f, 160f),
    )

    /** Ниже этой громкости слой не играет: его всё равно не слышно, пакеты не тратим. */
    private const val MIN_AUDIBLE = 0.1f

    /** Мощность взрыва: радиус, чуть усиленный/ослабленный уроном. При радиусе 5 и уроне 80 равна 5. */
    @JvmStatic
    fun power(radius: Float, damage: Float): Float {
        val damageFactor = (max(damage, 0f) / 80f).toDouble().pow(0.3).toFloat().coerceIn(0.6f, 1.8f)
        return (radius * damageFactor).coerceIn(0f, 60f)
    }

    /** Проигрывает взрыв с учётом мощности (только сервер). */
    @JvmStatic
    fun play(level: ServerLevel, pos: Vec3, power: Float) {
        val pitch = pitchFor(power)

        val regularWeight = 1f - smooth(8f, 14f, power)
        val hugeWeight = smooth(5.5f, 10f, power) * (1f - smooth(22f, 32f, power))
        val epicWeight = smooth(22f, 32f, power)

        playFamily(
            level, pos, power, pitch, regularWeight, REGULAR,
            ModSounds.EXPLOSION_CLOSE.get(), ModSounds.EXPLOSION_FAR.get(), ModSounds.EXPLOSION_VERY_FAR.get()
        )
        playFamily(
            level, pos, power, pitch, hugeWeight, HUGE,
            ModSounds.HUGE_EXPLOSION_CLOSE.get(), ModSounds.HUGE_EXPLOSION_FAR.get(), ModSounds.HUGE_EXPLOSION_VERY_FAR.get()
        )
        playFamily(
            level, pos, power, pitch, epicWeight, EPIC,
            ModSounds.EPIC_EXPLOSION_CLOSE.get(), ModSounds.EPIC_EXPLOSION_FAR.get(), ModSounds.EPIC_EXPLOSION_VERY_FAR.get()
        )
    }

    private fun playFamily(
        level: ServerLevel, pos: Vec3, power: Float, pitch: Float, weight: Float, anchors: Array<Anchor>,
        close: SoundEvent, far: SoundEvent, veryFar: SoundEvent
    ) {
        if (weight <= 0f) return
        val v = volumes(anchors, power)
        playLayer(level, close, pos, v[0] * weight, pitch)
        playLayer(level, far, pos, v[1] * weight, pitch)
        playLayer(level, veryFar, pos, v[2] * weight, pitch)
    }

    private fun playLayer(level: ServerLevel, sound: SoundEvent, pos: Vec3, volume: Float, pitch: Float) {
        if (volume < MIN_AUDIBLE) return
        SoundTool.playDistantSound(level, sound, pos, volume, pitch, null)
    }

    /** Линейная интерполяция громкостей слоёв между опорными точками (за краями держится крайнее значение). */
    private fun volumes(anchors: Array<Anchor>, p: Float): FloatArray {
        val first = anchors.first()
        val last = anchors.last()
        if (p <= first.power) return floatArrayOf(first.close, first.far, first.veryFar)
        if (p >= last.power) return floatArrayOf(last.close, last.far, last.veryFar)
        for (i in 0 until anchors.size - 1) {
            val a = anchors[i]
            val b = anchors[i + 1]
            if (p <= b.power) {
                val t = (p - a.power) / (b.power - a.power)
                return floatArrayOf(
                    a.close + (b.close - a.close) * t,
                    a.far + (b.far - a.far) * t,
                    a.veryFar + (b.veryFar - a.veryFar) * t,
                )
            }
        }
        return floatArrayOf(last.close, last.far, last.veryFar)
    }

    /**
     * Тон: 1.0 при мощности 5 (как РПГ). Каждое удвоение мощности понижает тон на 0.07 (минимум 0.75),
     * слабые взрывы звучат чуть выше (максимум 1.2).
     */
    private fun pitchFor(power: Float): Float {
        val octaves = (ln(max(power, 0.5f) / 5f) / ln(2f))
        return if (octaves >= 0f) {
            (1f - 0.07f * octaves).coerceAtLeast(0.75f)
        } else {
            (1f - 0.05f * octaves).coerceAtMost(1.2f)
        }
    }

    private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
