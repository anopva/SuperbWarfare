package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.network.message.send.InterceptorTargetModeMessage
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorMouseScrollHandler {
    @JvmStatic
    @SubscribeEvent
    fun onMouseScroll(event: InputEvent.MouseScrollingEvent) {
        val minecraft = net.minecraft.client.Minecraft.getInstance()
        val player = minecraft.player ?: return
        if (player.mainHandItem.item !is InterceptorItem) return
        // Без Shift колёсико работает как обычно (смена слота хотбара)
        if (!player.isShiftKeyDown) return

        val delta = event.scrollDelta
        if (delta == 0.0) return
        event.isCanceled = true
        sendPacketToServer(InterceptorTargetModeMessage(if (delta > 0.0) 1 else -1))
    }
}
