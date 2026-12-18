package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.message.send.InterceptorTargetModeMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.gui.screens.Screen
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/**
 * Shift + колёсико: смена режима выбора цели. Работает только пока дрон лежит на пусковой (не выпущен и нет перезарядки);
 * на пустой пусковой Shift + колёсико ничего не меняет, но и хотбар не листает.
 */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorMouseScrollHandler {
    @JvmStatic
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onMouseScroll(event: InputEvent.MouseScrollingEvent) {
        val player = localPlayer ?: return
        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem ?: return
        // Shift проверяем по физической клавише (как в остальных обработчиках мода), а не по состоянию приседания
        if (!Screen.hasShiftDown() && !player.isShiftKeyDown) return
        // Shift + колёсико с пусковой в руке никогда не листает хотбар, даже если режим менять нельзя
        event.isCanceled = true
        // дрон уже выпущен или идёт перезарядка — режим менять нечем
        if (!item.canChangeTargetMode(stack)) return

        val delta = event.scrollDelta
        if (delta == 0.0) return
        sendPacketToServer(InterceptorTargetModeMessage(if (delta > 0.0) 1 else -1))
    }
}
