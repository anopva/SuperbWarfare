package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.client.WingDroneEngineSoundClient
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.CameraType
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
class WingDroneSmoothEngineSoundInstance(private val drone: WingDroneEntity) :
    AbstractTickableSoundInstance(
        ModSounds.WING_DRONE_ENGINE_LOOP.get(), SoundSource.AMBIENT, drone.commandSenderWorld.random
    ) {

    private var smoothPitch = targetPitch()
    private var smoothVolume = 0f
    private var doppler = 0f
    /** Камера стоит на самом аппарате (вид от первого лица на мониторе): звук без привязки к месту. */
    private var inCockpit = false

    init {
        this.looping = true
        this.delay = 0
        // Не 0: SoundEngine.play пропускает звук с нулевой громкостью на старте (canStartSilent = false), и цикл не играл бы никогда
        this.volume = 0.01f
        this.pitch = smoothPitch
        this.x = drone.x
        this.y = drone.y
        this.z = drone.z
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

        // Вид от первого лица на мониторе: камера стоит на самом аппарате и двигается по кадрам, а позиция звука обновляется раз в тик.
        // Даже «лежащий на камере» звук отставал от слушателя на путь за тик (на 100 км/ч около 1,4 блока), а в следующий тик прыгал назад:
        // на такой близкой дистанции это пила в панораме и громкости с частотой 20 Гц, на слух дёрганье. Поэтому здесь звук без привязки
        // к месту (relative + без затухания по расстоянию, позиция 0), как у звука перезапуска для оператора. Условие: первое лицо и камера ближе COCKPIT_RANGE к аппарату (третье лицо монитора не ближе 2 блоков от центра модели и там звук нормальный).
        inCockpit = Minecraft.getInstance().options.cameraType == CameraType.FIRST_PERSON && distance < COCKPIT_RANGE
        if (inCockpit) {
            this.relative = true
            this.attenuation = SoundInstance.Attenuation.NONE
            this.x = 0.0
            this.y = 0.0
            this.z = 0.0
            return
        }
        this.relative = false
        this.attenuation = SoundInstance.Attenuation.LINEAR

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
        /** Режим «в кабине»: камера первого лица ближе этого расстояния до аппарата, блоков (бортовая камера около 1). */
        const val COCKPIT_RANGE = 3.0
        const val ANCHOR_RAMP = 8.0
    }
}
