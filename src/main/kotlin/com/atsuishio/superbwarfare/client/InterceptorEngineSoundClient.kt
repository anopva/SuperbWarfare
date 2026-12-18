package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorEngineSoundInstance
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.tools.localPlayer
import net.minecraft.client.Minecraft

/**
 * Запуск звука мотора перехватчика (только клиент). Зовётся каждый клиентский тик из InterceptorDroneEntity.
 * Если звук не играет (SoundEngine отбрасывает звук, пока дрон дальше радиуса слышимости), пробуем запустить снова раз в 5 тиков,
 * чтобы приближающийся дрон был слышен.
 */
object InterceptorEngineSoundClient {
    @JvmStatic
    fun tick(drone: InterceptorDroneEntity) {
        // The sound asset attenuates to silence at 96 blocks. Leave a small margin.
        val client = Minecraft.getInstance()
        if (drone.distanceToSqr(client.gameRenderer.mainCamera.position) > 100.0 * 100.0) return
        val current = drone.engineSound as? InterceptorEngineSoundInstance
        if (current != null) {
            if (current.finished) return
            val manager = Minecraft.getInstance().soundManager
            if (manager.isActive(current)) return
            if (drone.tickCount % 5 != 0) return
        }
        // свой только что запущенный дрон: передача тона отсчитывается от локального момента отделения (не зависит от пинга)
        val own = current == null && drone.tickCount < 20 && drone.ownerEntityId == (localPlayer?.id ?: -2)
        val elapsed = if (own) InterceptorLaunchPrediction.takeOver() else -1
        val instance = InterceptorEngineSoundInstance(drone, maxOf(0, elapsed), elapsed >= 0)
        drone.engineSound = instance
        Minecraft.getInstance().soundManager.play(instance)
    }
}
