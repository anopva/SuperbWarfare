package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Мост от конца раскрутки до прихода дрона по сети (только клиент стрелка). Дрон существует только на сервере, на клиенте
 * он появляется через пинг после отделения, и всё это время стрелок слышал бы тишину. Мост играет тот же цикл мотора
 * тоном и громкостью конца раскрутки (как InterceptorEngineSoundInstance в первые тики) у камеры и быстро гаснет,
 * когда появляется настоящий звук дрона (InterceptorLaunchPrediction.takeOver).
 */
@OnlyIn(Dist.CLIENT)
class InterceptorLaunchBridgeSoundInstance(private val player: Player) :
    AbstractTickableSoundInstance(
        ModSounds.INTERCEPTOR_ENGINE_LOOP.get(), SoundSource.AMBIENT, player.level().random
    ) {

    private var age = 0
    private var fade = -1

    init {
        this.looping = true
        this.delay = 0
        this.volume = 0.01f
        this.pitch = InterceptorEngineSoundInstance.HANDOVER_PITCH
        follow()
    }

    private fun follow() {
        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        this.x = camera.x
        this.y = camera.y
        this.z = camera.z
    }

    /** Настоящий звук дрона начался: мост гаснет за [FADE_TICKS] тика */
    fun fadeOut() {
        if (fade < 0) fade = 0
    }

    override fun tick() {
        age++
        if (player.isRemoved || !player.isAlive || age > MAX_TICKS) {
            stop()
            return
        }
        // тон и громкость идут по тому же графику, что у настоящего звука (выдержка, затем уход к скоростному тону)
        val f = InterceptorEngineSoundInstance.handoverFactor(age)
        var vol = Mth.lerp(f, BRIDGE_END_VOLUME, InterceptorEngineSoundInstance.HANDOVER_VOLUME)
        this.pitch = Mth.lerp(f, BRIDGE_END_PITCH, InterceptorEngineSoundInstance.HANDOVER_PITCH)
        vol *= InterceptorEngineSoundInstance.fadeIn(age)
        if (fade >= 0) {
            fade++
            if (fade > FADE_TICKS) {
                stop()
                return
            }
            vol *= 1.0f - fade / (FADE_TICKS + 1).toFloat()
        }
        this.volume = maxOf(0.01f, vol)
        follow()
    }

    private companion object {
        const val FADE_TICKS = 5
        /** Дрон не пришёл за 3 с (пинг не бывает таким, значит сервер не запустил дрон): мост сам останавливается */
        const val MAX_TICKS = 60
        /** Значения по скорости на старте дрона (скорость 0.5 из 2.5): MIN_PITCH + (MAX - MIN) * 0.2, громкость по формуле мотора */
        const val BRIDGE_END_PITCH = 0.91f
        const val BRIDGE_END_VOLUME = 0.43f
    }
}
