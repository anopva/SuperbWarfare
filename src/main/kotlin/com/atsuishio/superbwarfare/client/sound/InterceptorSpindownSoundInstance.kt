package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Спад звука раскрутки (только клиент): играется вместо обрыва, когда пусковую убрали из руки посреди раскрутки.
 * Запись interceptor_spindown_N подогнана под animation.interceptor.spindown_N: тон идёт по скорости винтов от
 * момента отмены до остановки, поэтому звук стихает вместе с винтами. Едет за игроком.
 *
 * @param bucket номер спада 3..10 (InterceptorItem.spinDownBucket)
 * @param pitchRatio поправка на то, что отмена случилась между ступенями (омега в момент отмены / омега ступени)
 */
@OnlyIn(Dist.CLIENT)
class InterceptorSpindownSoundInstance(private val player: Player, bucket: Int, pitchRatio: Float) :
    AbstractTickableSoundInstance(
        ModSounds.INTERCEPTOR_SPINDOWN[bucket - 3].get(), SoundSource.PLAYERS, player.level().random
    ) {

    private val local = player === net.minecraft.client.Minecraft.getInstance().player

    init {
        if (local) {
            this.relative = true
            this.attenuation = net.minecraft.client.resources.sounds.SoundInstance.Attenuation.NONE
        }
        this.looping = false
        this.delay = 0
        this.volume = 1.0f
        this.pitch = pitchRatio
        follow()
    }

    private fun follow() {
        if (local) {
            this.x = 0.0
            this.y = 0.0
            this.z = 0.0
            return
        }
        this.x = player.x
        this.y = player.eyeY
        this.z = player.z
    }

    override fun tick() {
        if (player.isRemoved || !player.isAlive) {
            stop()
            return
        }
        if (com.atsuishio.superbwarfare.item.misc.InterceptorItem.isSpinningUp(player.mainHandItem)) {
            this.volume *= 0.4f
            if (this.volume < 0.04f) stop()
        }
        follow()
    }
}
