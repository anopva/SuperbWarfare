package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

/** Направление прокрутки: +1 — следующий режим, -1 — предыдущий. */
@Serializable
data class InterceptorTargetModeMessage(val direction: Int, val slot: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        if (slot !in 0..8 || slot != player.inventory.selected || (direction != -1 && direction != 1)) return
        val stack = player.mainHandItem
        val item = stack.item
        if (item is InterceptorItem) item.changeTargetMode(player, stack, direction)
    }
}
