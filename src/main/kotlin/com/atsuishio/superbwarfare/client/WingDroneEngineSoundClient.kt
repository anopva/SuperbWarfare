package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.WingDroneSmoothEngineSoundInstance
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth

/**
 * Громкость звука двигателя «Wing Drone» (только клиент). Ближний цикл играет база через
 * [WingDroneEntity.getEngineSoundVolume], дальний цикл (WingDroneFlightSoundInstance) берёт громкость отсюда же,
 * поэтому высота и затухание по дальности считаются в одном месте.
 */
object WingDroneEngineSoundClient {
    private const val NEAR_FULL_RANGE = 32.0
    private const val COCKPIT_ENTER_RANGE = 3.0
    private const val COCKPIT_EXIT_RANGE = 4.5
    private const val NEAR_FADE_RANGE = 120.0
    private const val FAR_START = 28.0
    private const val FAR_RISE_RANGE = 42.0
    private const val FAR_END = 190.0
    private const val FAR_FADE_RANGE = 90.0

    /**
     * Расстояние считается от камеры, а не от игрока: оператор с монитором смотрит из самого аппарата и должен слышать
     * двигатель, даже когда стоит далеко от него.
     */
    private fun distanceToCamera(drone: WingDroneEntity): Double =
        Minecraft.getInstance().gameRenderer.mainCamera.position.distanceTo(drone.position())

    /** Чем выше аппарат над камерой, тем тише (до 55% на высоте 900 блоков). */
    private fun altitudeFactor(drone: WingDroneEntity): Float {
        val cameraY = Minecraft.getInstance().gameRenderer.mainCamera.position.y
        return Mth.clamp(1.0f - (Math.max(0.0, drone.y - cameraY) / 900.0).toFloat(), 0.55f, 1.0f)
    }

    /** Запускает (при необходимости) ближний цикл двигателя; зовётся каждый клиентский тик из WingDroneEntity. */
    @JvmStatic
    fun tickNear(drone: WingDroneEntity) {
        if (!drone.engineRunning()) return
        val current = drone.nearEngineSound as? WingDroneSmoothEngineSoundInstance
        val cockpit = wantsCockpit(drone, current?.cockpit == true)
        // isStopped сам по себе не признак «играет»: пропущенный движком звук никогда не стартует и не помечается остановленным
        if (current != null && !current.isStopped && Minecraft.getInstance().soundManager.isActive(current)) {
            if (current.cockpit == cockpit) return
            // Режим relative/attenuation нельзя поменять у играющего звука: заменяем экземпляр (тон и громкость переходят без скачка)
            current.stop()
        }
        val instance = WingDroneSmoothEngineSoundInstance(drone, cockpit, current)
        drone.nearEngineSound = instance
        Minecraft.getInstance().soundManager.play(instance)
    }

    /**
     * Режим «в кабине»: первое лицо и камера у самого аппарата (бортовая камера монитора около 1 блока). Гистерезис: войти при < 3 блоков,
     * выйти при > 4,5 (на разгоне позиция аппарата по тикам убегает от камеры по кадрам, и без запаса режим дёргался бы на пороге).
     */
    private fun wantsCockpit(drone: WingDroneEntity, wasCockpit: Boolean): Boolean {
        if (Minecraft.getInstance().options.cameraType != CameraType.FIRST_PERSON) return false
        return distanceToCamera(drone) < if (wasCockpit) COCKPIT_EXIT_RANGE else COCKPIT_ENTER_RANGE
    }

    /** Громкость от мощности: на малом газу 75%, на полном 100% (было 55%; выше 100% Minecraft не пропускает). */
    private fun throttleGain(drone: WingDroneEntity): Float = 0.75f + 0.25f * drone.getEngineThrottle()

    /** Громкость по затуханию двигателя; на входе после перезапуска по sin (равная мощность с уходящим звуком запуска). */
    private fun fadeGain(drone: WingDroneEntity): Float {
        val fade = drone.getEngineFade()
        return if (drone.isRestartFadeIn()) Mth.sin(fade * (Math.PI.toFloat() / 2f)) else fade
    }

    /** Ближний цикл: полная громкость до 32 блоков, затем линейно до нуля к 152. */
    @JvmStatic
    fun nearVolume(drone: WingDroneEntity): Float {
        val near = 1.0f - Mth.clamp(((distanceToCamera(drone) - NEAR_FULL_RANGE) / NEAR_FADE_RANGE).toFloat(), 0.0f, 1.0f)
        return near * altitudeFactor(drone) * fadeGain(drone) * throttleGain(drone)
    }

    /** Дальний цикл: нарастает с 28 до 70 блоков, затихает с 190 до 280. */
    @JvmStatic
    fun farVolume(drone: WingDroneEntity): Float {
        val distance = distanceToCamera(drone)
        val farIn = Mth.clamp(((distance - FAR_START) / FAR_RISE_RANGE).toFloat(), 0.0f, 1.0f)
        val farOut = 1.0f - Mth.clamp(((distance - FAR_END) / FAR_FADE_RANGE).toFloat(), 0.0f, 1.0f)
        return farIn * farOut * altitudeFactor(drone) * fadeGain(drone) * throttleGain(drone)
    }
}
