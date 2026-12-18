package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorEngineSoundInstance
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import net.minecraft.client.Minecraft

/**
 * Запуск звука мотора перехватчика (только клиент). Зовётся каждый клиентский тик из InterceptorDroneEntity.
 * Если звук не играет (SoundEngine отбрасывает звук, пока дрон дальше радиуса слышимости), пробуем запустить снова раз в 5 тиков,
 * чтобы приближающийся дрон был слышен.
 */
object InterceptorEngineSoundClient {
    @JvmStatic
    fun tick(drone: InterceptorDroneEntity) {
        val current = drone.engineSound as? InterceptorEngineSoundInstance
        if (current != null) {
            if (current.finished) return
            val manager = Minecraft.getInstance().soundManager
            if (manager.isActive(current)) return
            if (drone.tickCount % 5 != 0) return
        }
        val instance = InterceptorEngineSoundInstance(drone)
        drone.engineSound = instance
        Minecraft.getInstance().soundManager.play(instance)
    }
}
