package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

// Zero requests a reload. Do not reinterpret a refused launch as a reload.
@Serializable
data class InterceptorFireMessage(val slot: Int, val press: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        if (slot !in 0..8 || press < 0) return
        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem
        if (slot != player.inventory.selected || item == null) {
            if (press > 0) InterceptorItem.syncHotbarSlot(player, slot)
            return
        }
        if (press == 0) {
            item.tryReload(player, stack)
        } else if (!item.tryFire(player.level(), player, stack, press)) {
            InterceptorItem.syncHotbarSlot(player, slot)
        }
    }
}
