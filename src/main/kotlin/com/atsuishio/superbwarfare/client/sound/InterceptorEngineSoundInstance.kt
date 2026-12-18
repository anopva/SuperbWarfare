package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Звук мотора дрона-перехватчика (только клиент). Устроен как ближний цикл крылатого дрона
 * (WingDroneSmoothEngineSoundInstance): тон и громкость плавно ведутся от скорости, поверх — сглаженный доплер.
 *
 *  - разгон после пуска: тон растёт от [MIN_PITCH] до [MAX_PITCH], громкость — от [MIN_VOLUME] до полной;
 *  - «чихание» мотора перед отказом (скорость рваная и падает) слышно по тону автоматически;
 *  - мотор заглох (дрон падает): тон проваливается, громкость быстро гаснет, после чего звук останавливается;
 *  - доплер считается по вектору скорости с ограничением, вблизи камеры звук привязан к камере (без скачков панорамы).
 */
@OnlyIn(Dist.CLIENT)
class InterceptorEngineSoundInstance(
    private val drone: InterceptorDroneEntity,
    /**
     * Сколько тиков до появления дрона на клиенте уже играл локальный звук отделения (только у стрелка, см.
     * InterceptorLaunchPrediction): время передачи тона считается от локального момента отделения, а не от прихода дрона по сети.
     */
    private val ageOffset: Int = 0,
    private val crossfade: Boolean = false,
    val ownerAudio: Boolean = false
) :
    AbstractTickableSoundInstance(
        ModSounds.INTERCEPTOR_ENGINE_LOOP.get(), if (ownerAudio) SoundSource.PLAYERS else SoundSource.AMBIENT, drone.level().random
    ) {

    /** Звук закончился сам (мотор заглох) — перезапускать его не нужно. */
    var finished: Boolean = false
        private set

    private val refSpeed: Double = runCatching { InterceptorDroneEntity.CRUISE_SPEED }.getOrDefault(DEFAULT_REF_SPEED)

    private var smoothPitch: Float = targetPitch()
    private var smoothVolume: Float = targetVolume()
    private var doppler: Float = 0f
    private var localAge = 0
    private fun startupGain(): Float {
        val span = fadeIn(if (crossfade) localAge + ageOffset else drone.tickCount)
        return if (crossfade) span * (localAge / 6f).coerceIn(0f, 1f) else span
    }

    init {
        if (ownerAudio) {
            this.attenuation = net.minecraft.client.resources.sounds.SoundInstance.Attenuation.NONE
            this.relative = true
        }
        this.looping = true
        this.delay = 0
        // Не 0: SoundEngine.play пропускает звук с нулевой громкостью на старте, и цикл не заиграл бы никогда
        this.volume = maxOf(0.01f, smoothVolume * startupGain())
        this.pitch = smoothPitch
        if (ownerAudio) {
            this.x = 0.0
            this.y = 0.0
            this.z = 0.0
            this.volume *= ownerGain(drone.position().distanceTo(Minecraft.getInstance().gameRenderer.mainCamera.position))
        } else {
            this.x = drone.x
            this.y = drone.y
            this.z = drone.z
        }
    }

    /** Доля крейсерской скорости 0..1.2 */
    private fun speedRatio(): Float =
        (drone.deltaMovement.length() / refSpeed).coerceIn(0.0, 1.2).toFloat()

    /**
     * Передача от звука раскрутки (interceptor_spinup.ogg кончается на ~860-890 Гц на полных оборотах).
     * Тон цикла при пуске (скорость 0.5 из 2.5) был бы ~0.8 * 540 = 440 Гц, то есть октавный провал в момент отделения.
     * Поэтому первые [HANDOVER_HOLD_TICKS] тиков жизни дрона тон и громкость фиксированы на конце раскрутки, потом за
     * [HANDOVER_TICKS] тиков плавно уходят к значениям по скорости. Считается от возраста дрона, поэтому перезапуск звука (дрон вышел из радиуса слышимости
     * и вернулся) передачу не повторяет.
     */
    private fun handover(): Float {
        // первые HANDOVER_HOLD_TICKS тон строго фиксирован (конец раскрутки), и только потом плавный уход к тону по скорости
        return handoverFactor(maxOf(drone.syncedTick, drone.tickCount + ageOffset))
    }

    private fun targetPitch(): Float {
        if (drone.isOutOfFuel) return STALL_PITCH
        val base = MIN_PITCH + (MAX_PITCH - MIN_PITCH) * speedRatio()
        return Mth.lerp(handover(), base, HANDOVER_PITCH)
    }

    private fun targetVolume(): Float {
        if (drone.isOutOfFuel) return 0f
        val base = (MIN_VOLUME + (1f - MIN_VOLUME) * speedRatio().coerceAtMost(1f)) * BASE_VOLUME
        return Mth.lerp(handover(), base, maxOf(base, HANDOVER_VOLUME))
    }

    private fun finish() {
        finished = true
        stop()
    }

    override fun tick() {
        if (drone.isRemoved) {
            finish()
            return
        }
        if (localAge < 12) localAge++
        val falling = drone.isOutOfFuel

        smoothPitch += (targetPitch() - smoothPitch) * if (falling) FALL_PITCH_SMOOTHING else PITCH_SMOOTHING
        smoothVolume += (targetVolume() - smoothVolume) * if (falling) FALL_VOLUME_SMOOTHING else VOLUME_SMOOTHING
        if (falling && smoothVolume < 0.02f) {
            finish()
            return
        }

        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        if (!ownerAudio && drone.distanceToSqr(camera) > 104.0 * 104.0) {
            stop() // Not finished: allow restart on approach.
            return
        }
        val to = drone.position().subtract(camera)
        val distance = to.length()

        // Доплер: радиальная скорость (плюс = улетает), ограниченная и сглаженная; рядом с камерой выключен
        val radial = if (distance > 1.0e-3) drone.deltaMovement.dot(to) / distance else 0.0
        val weight = Mth.clamp((distance - DOPPLER_START) / DOPPLER_RAMP, 0.0, 1.0)
        val dopplerTarget = (-DOPPLER_DEPTH * Mth.clamp(radial / DOPPLER_FULL_SPEED, -1.0, 1.0) * weight).toFloat()
        doppler += (dopplerTarget - doppler) * DOPPLER_SMOOTHING

        this.pitch = Mth.clamp(smoothPitch + doppler, 0.5f, 1.6f)
        this.volume = maxOf(0.01f, smoothVolume * startupGain())

        if (ownerAudio) {
            this.volume *= ownerGain(distance)
            return
        }
        // Позиция: вблизи камеры звук лежит на камере (дрон шагает по 2 блока за тик), дальше плавно переходит к дрону
        val k = Mth.clamp((distance - ANCHOR_NEAR) / ANCHOR_RAMP, 0.0, 1.0)
        this.x = camera.x + to.x * k
        this.y = camera.y + to.y * k
        this.z = camera.z + to.z * k
    }

    private fun ownerGain(distance: Double): Float =
        (90.0 / (90.0 + (distance - 6.0).coerceAtLeast(0.0))).toFloat()

    companion object {
        fun fadeIn(ticks: Int): Float =
            kotlin.math.sin((ticks / 6f).coerceIn(0f, 1f) * 1.5707964f)

        /** 1.0 — тон и громкость конца раскрутки (выдержка), 0.0 — значения по скорости; ageTicks — тики после отделения */
        @JvmStatic
        fun handoverFactor(ageTicks: Int): Float {
            val t = 1f - Mth.clamp((ageTicks - HANDOVER_HOLD_TICKS) / HANDOVER_TICKS.toFloat(), 0f, 1f)
            return t * t * (3f - 2f * t)
        }

        const val DEFAULT_REF_SPEED = 2.5

        /** Тон на малой скорости / на крейсерской; при заглохшем моторе */
        const val MIN_PITCH = 0.54f
        const val MAX_PITCH = 0.94f

        /** Передача от раскрутки: 0.535 × 1650 Гц (наиболее сильная гармоника) ≈ 883 Гц, как конец interceptor_spinup */
        const val HANDOVER_PITCH = 0.535f
        const val HANDOVER_VOLUME = 0.9f
        /** Сколько тиков после отделения тон и громкость держатся неподвижно, затем [HANDOVER_TICKS] тиков плавного ухода */
        const val HANDOVER_HOLD_TICKS = 6
        const val HANDOVER_TICKS = 22
        const val STALL_PITCH = 0.5f

        /** Громкость на малой скорости (доля) и на крейсерской (множитель к громкости цикла) */
        const val MIN_VOLUME = 0.3f
        const val BASE_VOLUME = 0.9f

        const val PITCH_SMOOTHING = 0.15f
        const val VOLUME_SMOOTHING = 0.3f
        const val FALL_PITCH_SMOOTHING = 0.2f
        const val FALL_VOLUME_SMOOTHING = 0.15f

        const val DOPPLER_SMOOTHING = 0.2f
        const val DOPPLER_DEPTH = 0.1
        const val DOPPLER_FULL_SPEED = 1.5
        const val DOPPLER_START = 6.0
        const val DOPPLER_RAMP = 20.0
        const val ANCHOR_NEAR = 2.0
        const val ANCHOR_RAMP = 8.0
    }
}
