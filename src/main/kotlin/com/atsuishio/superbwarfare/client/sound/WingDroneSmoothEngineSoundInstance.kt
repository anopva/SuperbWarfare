package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.client.WingDroneEngineSoundClient
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Ближний цикл двигателя «Wing Drone» (только клиент). Заменяет базовый VehicleSoundInstance.EngineSound, у которого на высокой
 * скорости звук «дёргался»:
 *  - доплер базы считается как atan(разница расстояний между тиками) до КАМЕРЫ, а камера двигается по кадрам (partialTicks),
 *    сущность по тикам: на скорости 2+ блока/тик разница прыгает от тика к тику, и тон скачет;
 *  - позиция звука шагает раз в тик на блок-два, из-за чего на близкой дистанции прыгает панорама и громкость.
 * Здесь тон, доплер и громкость сглаживаются, доплер считается по вектору скорости с ограничением, а рядом с камерой
 * (оператор смотрит из самого аппарата) звук привязывается к камере, чтобы он не шагал относительно слушателя.
 */
@OnlyIn(Dist.CLIENT)
class WingDroneSmoothEngineSoundInstance(
    private val drone: WingDroneEntity,
    /**
     * Режим «в кабине» (камера на самом аппарате). Задаётся ТОЛЬКО при создании: SoundEngine читает relative и attenuation один раз
     * в play(), позже их смена игнорируется, а позиция (0, 0, 0) у обычного (не relative) звука означает точку мира 0,0,0, то есть тишину.
     * Раньше режим переключался на лету, и при разгоне (расстояние до камеры около порога) звук пропадал и появлялся. Теперь смену режима
     * делает WingDroneEngineSoundClient.tickNear: останавливает этот экземпляр и запускает новый с нужным режимом.
     */
    val cockpit: Boolean,
    /** Предыдущий экземпляр: тон, доплер и громкость переходят в новый без скачка при смене режима. */
    previous: WingDroneSmoothEngineSoundInstance? = null
) :
    AbstractTickableSoundInstance(
        ModSounds.WING_DRONE_ENGINE_LOOP.get(), SoundSource.AMBIENT, drone.commandSenderWorld.random
    ) {

    private var smoothPitch: Float = previous?.smoothPitch ?: targetPitch()
    private var smoothVolume: Float = previous?.smoothVolume ?: 0f
    private var doppler: Float = previous?.doppler ?: 0f

    init {
        this.looping = true
        this.delay = 0
        // Не 0: SoundEngine.play пропускает звук с нулевой громкостью на старте (canStartSilent = false), и цикл не играл бы никогда
        this.volume = maxOf(0.01f, smoothVolume)
        this.pitch = smoothPitch
        if (cockpit) {
            // Звук без привязки к месту (relative + без затухания, позиция 0): это должно быть выставлено до play()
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

    /** stop() у AbstractTickableSoundInstance protected: снаружи (WingDroneEngineSoundClient) вызываем через этот метод. */
    fun halt() {
        stop()
    }

    /** Тон от «оборотов» (power сервер ведёт плавно по скорости): те же пороги, что у базового EngineSound. */
    private fun targetPitch(): Float {
        val power = drone.power
        val pitch = when {
            power < 0.5f -> 0.6f + power * 0.4f
            power <= 1f -> 0.8f + (power - 0.5f) * 0.4f
            else -> minOf(power, 1.5f)
        }
        return Mth.abs(pitch)
    }

    override fun tick() {
        if (drone.isRemoved || !drone.engineRunning()) {
            this.stop()
            return
        }
        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        val to = drone.position().subtract(camera)
        val distance = to.length()

        // Тон: медленно догоняет цель, чтобы шаги синхронизации power раз в тик не слышались
        smoothPitch += (targetPitch() - smoothPitch) * PITCH_SMOOTHING

        // Доплер: радиальная скорость (блоков/тик, плюс = улетает), ограниченная и сглаженная. Рядом с камерой выключен.
        val radial = if (distance > 1.0e-3) drone.deltaMovement.dot(to) / distance else 0.0
        val weight = Mth.clamp((distance - DOPPLER_START) / DOPPLER_RAMP, 0.0, 1.0)
        val dopplerTarget = (-DOPPLER_DEPTH * Mth.clamp(radial / DOPPLER_FULL_SPEED, -1.0, 1.0) * weight).toFloat()
        doppler += (dopplerTarget - doppler) * DOPPLER_SMOOTHING
        this.pitch = Mth.clamp(smoothPitch + doppler, 0.5f, 1.6f)

        // Громкость: расстояние и затухание считает WingDroneEngineSoundClient, здесь только сглаживание
        smoothVolume += (WingDroneEngineSoundClient.nearVolume(drone) - smoothVolume) * VOLUME_SMOOTHING
        this.volume = smoothVolume

        // В кабине звук relative (см. cockpit): позицию не трогаем
        if (cockpit) return

        // Позиция: вблизи камеры звук лежит на камере (нет шагов и скачков панорамы), дальше плавно переходит к аппарату
        val k = Mth.clamp((distance - ANCHOR_NEAR) / ANCHOR_RAMP, 0.0, 1.0)
        this.x = camera.x + to.x * k
        this.y = camera.y + to.y * k
        this.z = camera.z + to.z * k
    }

    private companion object {
        const val PITCH_SMOOTHING = 0.12f
        const val VOLUME_SMOOTHING = 0.4f
        const val DOPPLER_SMOOTHING = 0.2f
        /** Доплер: сдвиг тона не больше этого значения при радиальной скорости DOPPLER_FULL_SPEED. */
        const val DOPPLER_DEPTH = 0.08
        const val DOPPLER_FULL_SPEED = 1.5
        const val DOPPLER_START = 6.0
        const val DOPPLER_RAMP = 20.0
        const val ANCHOR_NEAR = 2.0
        const val ANCHOR_RAMP = 8.0
    }
}
