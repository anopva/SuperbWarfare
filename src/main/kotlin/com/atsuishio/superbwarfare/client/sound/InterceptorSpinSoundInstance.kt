package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Звук раскрутки винтов у стрелка (только клиент). Играется сразу в момент ЛКМ, без задержки на пинг,
 * и едет вместе с игроком. Сервер этому игроку звук раскрутки не шлёт (см. InterceptorItem.tryFire),
 * у остальных игроков звук тоже следует за стрелком.
 *
 * Если пусковую убрали из руки посреди раскрутки, звук раскрутки обрывается (2 тика), а вместо него играется
 * [InterceptorSpindownSoundInstance]: спад тона вместе со спадом винтов (animation.interceptor.spindown_N).
 *
 * Гаснет за [FADE_TICKS] тиков (а не обрывается), если:
 *  - игрок умер / вышел / сменил измерение;
 *  - пусковая убрана из основной руки;
 *  - раскрутка отменена сервером (лимит дронов: сервер возвращает метку в исходное состояние).
 * В последние [NATURAL_END_TICKS] тиков метки больше не проверяются: раскрутка кончилась сама, звук доигрывает свой хвост.
 */
@OnlyIn(Dist.CLIENT)
class InterceptorSpinSoundInstance(private val player: Player) :
    AbstractTickableSoundInstance(
        ModSounds.INTERCEPTOR_SPINUP.get(), SoundSource.PLAYERS, player.level().random
    ) {

    private var age = 0
    private var fade = -1
    private var fadeTicks = FADE_TICKS

    private val gain = if (player === Minecraft.getInstance().player) 1.35f else 0.7f
    private val local = player === net.minecraft.client.Minecraft.getInstance().player

    init {
        if (local) {
            this.relative = true
            this.attenuation = net.minecraft.client.resources.sounds.SoundInstance.Attenuation.NONE
        }
        this.looping = false
        this.delay = 0
        this.volume = gain
        this.pitch = 1.0f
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

    private fun shouldStop(): Boolean {
        if (player.isRemoved || !player.isAlive) return true
        val stack = player.mainHandItem
        if (stack.item !is InterceptorItem) return age > 2 || player === Minecraft.getInstance().player
        // Метка приходит с сервера (и может на миг откатиться синхронизацией инвентаря), поэтому ей даётся время
        if ((age > 2 || player === Minecraft.getInstance().player) &&
            !InterceptorItem.isSpinningUp(stack) && !InterceptorItem.isLaunched(stack) &&
            stack.tag?.contains(InterceptorItem.TAG_SPINDOWN_START) == true) return true
        if (age in TAG_GRACE_TICKS until (InterceptorItem.SPINUP_TICKS - NATURAL_END_TICKS).toInt()) {
            return !InterceptorItem.isSpinningUp(stack)
        }
        return false
    }

    fun release() {
        if (fade >= 0 || isStopped) return
        fade = 0
        startSpindown()
    }

    override fun tick() {
        age++
        if (fade < 0 && shouldStop()) {
            fade = 0
            startSpindown()
        }
        if (fade >= 0) {
            fade++
            val k = 1.0f - fade / fadeTicks.toFloat()
            if (k <= 0.0f) {
                stop()
                return
            }
            this.volume = gain * Mth.clamp(k, 0.0f, 1.0f)
        }
        if (!player.isRemoved) follow()
    }

    /** Пусковую убрали из руки до конца раскрутки: дальше звук спада в такт винтам, а эта запись быстро гаснет */
    private fun startSpindown() {
        if (player.isRemoved || !player.isAlive) return
        if (InterceptorItem.isSpinningUp(player.mainHandItem)) return
        if (InterceptorItem.isLaunched(player.mainHandItem)) return
        val bucket = InterceptorItem.spinDownBucket(age.toLong())
        if (bucket < 3) return
        // отмена случилась между ступенями: подгоняем тон по оборотам (запись спада рассчитана на начало ступени)
        val ratio = (OMEGA[age.coerceIn(0, 40)] / OMEGA[bucket * 4]).coerceIn(0.85f, 1.2f)
        fadeTicks = 2
        // Avoid adding a tickable sound while SoundEngine iterates that list.
        com.atsuishio.superbwarfare.tools.queueClientWorkIfDelayed(1) {
            if (!player.isRemoved && player.isAlive && player.level() === Minecraft.getInstance().level &&
                !InterceptorItem.isSpinningUp(player.mainHandItem)) {
                Minecraft.getInstance().soundManager.play(InterceptorSpindownSoundInstance(player, bucket, ratio))
            }
        }
    }

    companion object {
        /** Скорость винтов (град/с) по тикам раскрутки 0..40, из animation.interceptor.spinup */
        private val OMEGA = floatArrayOf(
            37f, 72f, 103f, 131f, 157f, 181f, 204f, 227f, 250f, 273f, 298f, 324f, 351f, 380f, 411f, 444f, 478f, 515f, 554f,
            594f, 636f, 680f, 725f, 772f, 821f, 870f, 921f, 973f, 1025f, 1079f, 1134f, 1189f, 1246f, 1304f, 1364f, 1424f,
            1487f, 1552f, 1620f, 1691f, 1765f
        )

        const val FADE_TICKS = 4
        /** Первые тики метку раскрутки не проверяем: она ещё не вернулась с сервера */
        const val TAG_GRACE_TICKS = 10
        const val NATURAL_END_TICKS = 3
    }
}
