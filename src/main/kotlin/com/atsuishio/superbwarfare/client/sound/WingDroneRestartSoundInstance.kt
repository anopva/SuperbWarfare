package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Звук перезапуска двигателя «Wing Drone» после остановки в полёте (только клиент, wing_drone_engine_start, 3 секунды).
 * Раньше он шёл три секунды на постоянной громкости поверх нарастающего цикла двигателя и в конце обрывался, из-за чего на стыке
 * был громкий всплеск и резкий обрыв. Теперь пока работает стартёр (ENGINE_RESTARTING) он звучит в полную силу, а когда двигатель схватил,
 * уходит под цикл по cos, пока цикл входит по sin (равная мощность, суммарная громкость ровная). Длительность перехода
 * ([WingDroneEntity.ENGINE_FADE_RESTART_RISE_STEP]) подогнана так, чтобы переход кончался вместе с самим звуком.
 * Оператор (смотрит через монитор) слышит звук без привязки к месту, остальные из точки аппарата.
 */
@OnlyIn(Dist.CLIENT)
class WingDroneRestartSoundInstance(private val drone: WingDroneEntity, private val operator: Boolean, private val baseVolume: Float) :
    AbstractTickableSoundInstance(ModSounds.WING_DRONE_ENGINE_START.get(), SoundSource.NEUTRAL, drone.level().random) {

    private var age = 0
    private var idleRunning = 0
    private var lastGain = 1f
    private var fadeOut = 0

    init {
        this.looping = false
        this.delay = 0
        this.volume = baseVolume
        this.pitch = 1.0f
        if (operator) {
            this.relative = true
            this.attenuation = SoundInstance.Attenuation.NONE
            this.x = 0.0
            this.y = 0.0
            this.z = 0.0
        } else {
            this.x = drone.x
            this.y = drone.y
            this.z = drone.z
        }
    }

    override fun tick() {
        age++
        val state = drone.getEngineState()
        // Флаг входа цикла ставит тик сущности, поэтому конец перехода засчитываем только после трёх тиков подряд (без гонки порядка тиков)
        idleRunning = if (state == WingDroneEntity.ENGINE_RUNNING && !drone.isRestartFadeIn()) idleRunning + 1 else 0
        // Цикл уже вошёл на полную (звук запуска дошёл до тишины сам): больше не нужен
        if (age > MAX_TICKS || idleRunning >= 3) {
            this.stop()
            return
        }
        // Заглох снова или пропал: звук быстро затихает, а не обрывается
        if (drone.isRemoved || state == WingDroneEntity.ENGINE_STALLED) {
            fadeOut++
            val k = 1f - fadeOut / FADE_OUT_TICKS.toFloat()
            if (k <= 0f) this.stop() else this.volume = baseVolume * lastGain * k
            return
        }
        if (!operator) {
            this.x = drone.x
            this.y = drone.y
            this.z = drone.z
        }
        val gain = if (state == WingDroneEntity.ENGINE_RUNNING) Mth.cos(drone.getEngineFade() * (Math.PI.toFloat() / 2f)) else 1f
        lastGain = gain
        this.volume = baseVolume * gain
    }

    private companion object {
        const val MAX_TICKS = 80
        const val FADE_OUT_TICKS = 5
    }
}
