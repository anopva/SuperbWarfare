package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.WingDroneRestartSoundInstance
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource

/**
 * Звуки и дым при случайной остановке двигателя в полёте (только клиент). Вызывается из тика сущности при смене состояния:
 * заглох (звук остановки), стартёр (звук запуска), двигатель схватил (клуб дыма, цикл двигателя возвращается сам).
 * Оператору, который смотрит через монитор, звуки играют без привязки к расстоянию, остальным из точки дрона.
 */
object WingDroneStallClient {
    @JvmStatic
    fun onStateChange(drone: WingDroneEntity, from: Int, to: Int) {
        when (to) {
            WingDroneEntity.ENGINE_STALLED -> play(drone, ModSounds.WING_DRONE_ENGINE_STOP.get(), 1.15f, 1.6f)
            WingDroneEntity.ENGINE_RESTARTING -> Minecraft.getInstance().soundManager.play(
                WingDroneRestartSoundInstance(drone, isOperator(drone), if (isOperator(drone)) 1f else 1.6f)
            )
            WingDroneEntity.ENGINE_RUNNING -> if (from == WingDroneEntity.ENGINE_RESTARTING) puff(drone)
        }
    }

    private fun isOperator(drone: WingDroneEntity): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) &&
            tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == drone.stringUUID
    }

    private fun play(drone: WingDroneEntity, sound: SoundEvent, pitch: Float, volume: Float) {
        if (isOperator(drone)) {
            Minecraft.getInstance().soundManager.play(SimpleSoundInstance.forUI(sound, pitch, 1f))
        } else {
            drone.level().playLocalSound(drone.x, drone.y, drone.z, sound, SoundSource.NEUTRAL, volume, pitch, false)
        }
    }

    /** Двигатель схватил: короткий выброс дыма из трубы. */
    private fun puff(drone: WingDroneEntity) {
        val level = drone.level()
        val muzzle = drone.getExhaustMuzzle()
        val back = drone.getExhaustBack()
        val random = level.random
        repeat(8) {
            level.addParticle(
                ParticleTypes.LARGE_SMOKE,
                muzzle.x, muzzle.y, muzzle.z,
                back.x * 0.12 + (random.nextDouble() - 0.5) * 0.04,
                0.01 + random.nextDouble() * 0.02,
                back.z * 0.12 + (random.nextDouble() - 0.5) * 0.04
            )
        }
    }
}
