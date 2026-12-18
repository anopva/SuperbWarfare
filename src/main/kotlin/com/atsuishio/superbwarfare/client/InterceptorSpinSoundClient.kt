package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorSpinSoundInstance
import java.lang.ref.WeakReference
import net.minecraft.client.Minecraft
import java.util.WeakHashMap
import net.minecraft.world.entity.player.Player

/** Запуск локального звука раскрутки винтов (только клиент); зовётся из InterceptorControlsHandler после успешного tryFire. */
object InterceptorSpinSoundClient {
    private val playing = WeakHashMap<Player, WeakReference<InterceptorSpinSoundInstance>>()

    fun release(player: Player) {
        playing[player]?.get()?.release()
    }

    fun start(player: Player) {
        val manager = Minecraft.getInstance().soundManager
        // на случай повторного нажатия: старый экземпляр не должен играть поверх нового
        playing[player]?.get()?.let { manager.stop(it) }
        val sound = InterceptorSpinSoundInstance(player)
        playing[player] = WeakReference(sound)
        manager.play(sound)
    }
}
