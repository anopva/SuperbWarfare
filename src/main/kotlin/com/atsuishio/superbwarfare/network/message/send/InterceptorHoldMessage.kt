package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@Serializable
data class InterceptorHoldMessage(val complete: Boolean, val slot: Int, val press: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        // A release may arrive after the vanilla hotbar change. Only a
        // confirmation needs the slot still selected. finishHold checks owner and press.
        if (slot !in 0..8 || press <= 0 || (complete && slot != player.inventory.selected)) return
        val stack = player.inventory.getItem(slot)
        (stack.item as? InterceptorItem)?.finishHold(player, stack, complete, press)
    }
}
