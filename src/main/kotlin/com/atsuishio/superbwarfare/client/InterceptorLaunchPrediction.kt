package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorLaunchBridgeSoundInstance
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/**
 * Отделение дрона у стрелка по локальным часам, без зависимости от пинга (как раскрутка и звуки пистолетов).
 *
 * Сервер отделяет дрон через SPINUP_TICKS после прихода пакета ЛКМ, а клиент узнаёт об этом ещё через пинг (появление
 * сущности, звук, метка запуска). Поэтому стрелок сам считает 40 тиков от нажатия ЛКМ и в этот момент:
 *  - играет звук отделения (серверный звук стрелку не шлётся, см. InterceptorItem.launchDrone);
 *  - включает мост ([InterceptorLaunchBridgeSoundInstance]), который держит тон мотора до прихода дрона по сети.
 * Когда дрон приходит, его звук (InterceptorEngineSoundInstance) отсчитывает передачу тона от локального момента отделения.
 * Другие игроки слышат серверные звуки как раньше. Если за 20 тиков после нажатия раскрутка так и не подтвердилась
 * (сервер отказал: лимит дронов) или пусковую убрали из руки, предсказание отменяется.
 */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorLaunchPrediction {
    private const val CONFIRM_TICKS = 20L
    /** Позже этого после локального отделения дрон считается не нашим новым (звук после перезапуска/возврата в зону слышимости) */
    private const val TAKEOVER_WINDOW_TICKS = 100L

    private var tick = 0L
    private var armedAt = -1L
    private var launchAt = -1L
    private var launchedAt = -1L
    private var bridge: InterceptorLaunchBridgeSoundInstance? = null

    /** Сразу после успешного локального tryFire (ЛКМ) */
    @JvmStatic
    fun arm() {
        armedAt = tick
        launchAt = tick + InterceptorItem.SPINUP_TICKS
        launchedAt = -1L
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        tick++
        if (bridge?.isStopped == true) bridge = null
        if (launchAt < 0) return
        val player = localPlayer
        if (player == null || mc.level == null) {
            launchAt = -1L
            return
        }
        val held = player.mainHandItem
        val spinning = held.item is InterceptorItem && InterceptorItem.isSpinningUp(held)
        if (!spinning && tick - armedAt >= CONFIRM_TICKS) {
            launchAt = -1L
            return
        }
        if (tick < launchAt) return
        launchAt = -1L
        launchedAt = tick
        mc.soundManager.play(SimpleSoundInstance.forUI(ModSounds.INTERCEPTOR_LAUNCH_ENGINE.get(), 1.0f, 0.8f))
        val instance = InterceptorLaunchBridgeSoundInstance(player)
        bridge = instance
        mc.soundManager.play(instance)
    }

    /**
     * Звук своего дрона начался (дрон пришёл по сети): гасим мост и возвращаем, сколько тиков прошло с локального отделения.
     * Для чужих дронов и для перезапуска звука позже окна возвращает 0 и мост не трогает.
     */
    @JvmStatic
    fun takeOver(): Int {
        if (launchedAt < 0) return 0
        val elapsed = tick - launchedAt
        launchedAt = -1L
        bridge?.fadeOut()
        bridge = null
        return if (elapsed in 0..TAKEOVER_WINDOW_TICKS) elapsed.toInt() else 0
    }
}
