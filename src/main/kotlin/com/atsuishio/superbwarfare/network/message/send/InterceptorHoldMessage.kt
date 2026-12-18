package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@Serializable
data class InterceptorHoldMessage(val complete: Boolean, val slot: Int, val press: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        if (slot !in 0..8 || slot != player.inventory.selected) return
        val stack = player.mainHandItem
        (stack.item as? InterceptorItem)?.finishHold(player, stack, complete, press)
    }
}
