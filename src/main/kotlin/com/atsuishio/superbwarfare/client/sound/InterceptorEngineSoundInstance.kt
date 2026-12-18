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
class InterceptorEngineSoundInstance(private val drone: InterceptorDroneEntity) :
    AbstractTickableSoundInstance(
        ModSounds.INTERCEPTOR_ENGINE_LOOP.get(), SoundSource.AMBIENT, drone.level().random
    ) {

    /** Звук закончился сам (мотор заглох) — перезапускать его не нужно. */
    var finished: Boolean = false
        private set

    private val refSpeed: Double = runCatching { InterceptorDroneEntity.CRUISE_SPEED }.getOrDefault(DEFAULT_REF_SPEED)

    private var smoothPitch: Float = targetPitch()
    private var smoothVolume: Float = targetVolume()
    private var doppler: Float = 0f

    init {
        this.looping = true
        this.delay = 0
        // Не 0: SoundEngine.play пропускает звук с нулевой громкостью на старте, и цикл не заиграл бы никогда
        this.volume = maxOf(0.01f, smoothVolume)
        this.pitch = smoothPitch
        this.x = drone.x
        this.y = drone.y
        this.z = drone.z
    }

    /** Доля крейсерской скорости 0..1.2 */
    private fun speedRatio(): Float =
        (drone.deltaMovement.length() / refSpeed).coerceIn(0.0, 1.2).toFloat()

    private fun targetPitch(): Float =
        if (drone.isOutOfFuel) STALL_PITCH else MIN_PITCH + (MAX_PITCH - MIN_PITCH) * speedRatio()

    private fun targetVolume(): Float =
        if (drone.isOutOfFuel) 0f else (MIN_VOLUME + (1f - MIN_VOLUME) * speedRatio().coerceAtMost(1f)) * BASE_VOLUME

    private fun finish() {
        finished = true
        stop()
    }

    override fun tick() {
        if (drone.isRemoved) {
            finish()
            return
        }
        val falling = drone.isOutOfFuel

        smoothPitch += (targetPitch() - smoothPitch) * if (falling) FALL_PITCH_SMOOTHING else PITCH_SMOOTHING
        smoothVolume += (targetVolume() - smoothVolume) * if (falling) FALL_VOLUME_SMOOTHING else VOLUME_SMOOTHING
        if (falling && smoothVolume < 0.02f) {
            finish()
            return
        }

        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        val to = drone.position().subtract(camera)
        val distance = to.length()

        // Доплер: радиальная скорость (плюс = улетает), ограниченная и сглаженная; рядом с камерой выключен
        val radial = if (distance > 1.0e-3) drone.deltaMovement.dot(to) / distance else 0.0
        val weight = Mth.clamp((distance - DOPPLER_START) / DOPPLER_RAMP, 0.0, 1.0)
        val dopplerTarget = (-DOPPLER_DEPTH * Mth.clamp(radial / DOPPLER_FULL_SPEED, -1.0, 1.0) * weight).toFloat()
        doppler += (dopplerTarget - doppler) * DOPPLER_SMOOTHING

        this.pitch = Mth.clamp(smoothPitch + doppler, 0.5f, 1.6f)
        this.volume = maxOf(0.01f, smoothVolume)

        // Позиция: вблизи камеры звук лежит на камере (дрон шагает по 2 блока за тик), дальше плавно переходит к дрону
        val k = Mth.clamp((distance - ANCHOR_NEAR) / ANCHOR_RAMP, 0.0, 1.0)
        this.x = camera.x + to.x * k
        this.y = camera.y + to.y * k
        this.z = camera.z + to.z * k
    }

    private companion object {
        const val DEFAULT_REF_SPEED = 2.5

        /** Тон на малой скорости / на крейсерской; при заглохшем моторе */
        const val MIN_PITCH = 0.7f
        const val MAX_PITCH = 1.3f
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
