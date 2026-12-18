package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorSpinSoundInstance
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.Minecraft
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.player.Player

/** Запуск локального звука раскрутки винтов (только клиент); зовётся из InterceptorControlsHandler после успешного tryFire. */
object InterceptorSpinSoundClient {
    fun start(player: Player) {
        val manager = Minecraft.getInstance().soundManager
        // на случай повторного нажатия: старый экземпляр не должен играть поверх нового
        manager.stop(ModSounds.INTERCEPTOR_SPINUP.id, SoundSource.PLAYERS)
        manager.play(InterceptorSpinSoundInstance(player))
    }
}
