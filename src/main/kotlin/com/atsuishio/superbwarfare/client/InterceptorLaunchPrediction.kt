package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.InterceptorLaunchBridgeSoundInstance
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/** Local audio covers the time between confirming the hold and receiving the drone. */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorLaunchPrediction {
    private const val TAKEOVER_WINDOW_TICKS = 60L
    private var tick = 0L
    private var launchedAt = -1L
    private var bridge: InterceptorLaunchBridgeSoundInstance? = null

    fun beginBridge(player: net.minecraft.world.entity.player.Player) {
        cancel()
        launchedAt = tick
        val sound = InterceptorLaunchBridgeSoundInstance(player)
        bridge = sound
        mc.soundManager.play(sound)
    }

    fun cancel() {
        launchedAt = -1L
        bridge?.fadeOut()
        bridge = null
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (mc.level == null || localPlayer == null) {
            cancel()
            return
        }
        if (mc.isPaused) return
        tick++
        if (bridge?.isStopped == true || (launchedAt >= 0 && tick - launchedAt > TAKEOVER_WINDOW_TICKS)) cancel()
    }

    @JvmStatic
    fun takeOver(): Int {
        if (launchedAt < 0) return -1
        val elapsed = tick - launchedAt
        launchedAt = -1L
        bridge?.fadeOut()
        bridge = null
        return if (elapsed in 0..TAKEOVER_WINDOW_TICKS) elapsed.toInt() else -1
    }
}
