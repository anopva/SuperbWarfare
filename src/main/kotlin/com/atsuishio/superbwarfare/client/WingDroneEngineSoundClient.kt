package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.WingDroneSmoothEngineSoundInstance
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth

/**
 * Громкость звука двигателя «Wing Drone» (только клиент). Ближний цикл играет база через
 * [WingDroneEntity.getEngineSoundVolume], дальний цикл (WingDroneFlightSoundInstance) берёт громкость отсюда же,
 * поэтому высота и затухание по дальности считаются в одном месте.
 */
object WingDroneEngineSoundClient {
    private const val NEAR_FULL_RANGE = 24.0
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
        // isStopped сам по себе не признак «играет»: пропущенный движком звук никогда не стартует и не помечается остановленным
        if (current != null && !current.isStopped && Minecraft.getInstance().soundManager.isActive(current)) return
        val instance = WingDroneSmoothEngineSoundInstance(drone)
        drone.nearEngineSound = instance
        Minecraft.getInstance().soundManager.play(instance)
    }

    /** Громкость от мощности: на малом газу 55%, на полном 100% (как у FPV громкость растёт с power, только мягче). */
    private fun throttleGain(drone: WingDroneEntity): Float = 0.55f + 0.45f * drone.getEngineThrottle()

    /** Громкость по затуханию двигателя; на входе после перезапуска по sin (равная мощность с уходящим звуком запуска). */
    private fun fadeGain(drone: WingDroneEntity): Float {
        val fade = drone.getEngineFade()
        return if (drone.isRestartFadeIn()) Mth.sin(fade * (Math.PI.toFloat() / 2f)) else fade
    }

    /** Ближний цикл: полная громкость до 24 блоков, затем линейно до нуля к 144. */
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
