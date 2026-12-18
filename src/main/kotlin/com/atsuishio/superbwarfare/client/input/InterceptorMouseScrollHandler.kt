package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.message.send.InterceptorTargetModeMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.gui.screens.Screen
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import com.atsuishio.superbwarfare.tools.notInGame
import com.atsuishio.superbwarfare.init.ModMobEffects
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorMouseScrollHandler {
    private var lastStep = 0L
    private var lastSlot = -1
    private var lastDirection = 0

    @JvmStatic
    fun consumeWheel(horizontal: Double, vertical: Double): Boolean {
        if (notInGame) return false
        val player = localPlayer ?: return false
        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem ?: return false
        if (player.isSpectator || (!Screen.hasShiftDown() && !player.isShiftKeyDown)) return false
        val delta = if (vertical != 0.0) vertical else -horizontal
        if (delta == 0.0 || !delta.isFinite()) return false
        if (!item.canChangeTargetMode(stack) || player.hasEffect(ModMobEffects.SHOCK.get())) return true
        val direction = if (delta > 0.0) 1 else -1
        val slot = player.inventory.selected
        val now = System.nanoTime()
        // Collapse small high-resolution wheel bursts, not deliberate reversals.
        if (slot == lastSlot && direction == lastDirection && now - lastStep in 0L until 65_000_000L) return true
        lastStep = now
        lastSlot = slot
        lastDirection = direction
        syncInterceptorSlot()
        sendPacketToServer(InterceptorTargetModeMessage(direction, slot))
        return true
    }

    // The raw hook cancels before Forge dispatches, so the two paths cannot double-step.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onMouseScroll(event: InputEvent.MouseScrollingEvent) {
        if (consumeWheel(0.0, event.scrollDelta)) event.isCanceled = true
    }
}
