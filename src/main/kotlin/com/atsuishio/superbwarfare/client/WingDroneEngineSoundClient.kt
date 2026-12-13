package com.atsuishio.superbwarfare.client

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

    /** Ближний цикл: полная громкость до 24 блоков, затем линейно до нуля к 144. */
    @JvmStatic
    fun nearVolume(drone: WingDroneEntity): Float {
        val near = 1.0f - Mth.clamp(((distanceToCamera(drone) - NEAR_FULL_RANGE) / NEAR_FADE_RANGE).toFloat(), 0.0f, 1.0f)
        return near * altitudeFactor(drone) * drone.getEngineFade()
    }

    /** Дальний цикл: нарастает с 28 до 70 блоков, затихает с 190 до 280. */
    @JvmStatic
    fun farVolume(drone: WingDroneEntity): Float {
        val distance = distanceToCamera(drone)
        val farIn = Mth.clamp(((distance - FAR_START) / FAR_RISE_RANGE).toFloat(), 0.0f, 1.0f)
        val farOut = 1.0f - Mth.clamp(((distance - FAR_END) / FAR_FADE_RANGE).toFloat(), 0.0f, 1.0f)
        return farIn * farOut * altitudeFactor(drone) * drone.getEngineFade()
    }
}
