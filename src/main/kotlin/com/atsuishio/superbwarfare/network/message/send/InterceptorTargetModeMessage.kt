package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

/** Направление прокрутки: +1 — следующий режим, -1 — предыдущий. */
@Serializable
data class InterceptorTargetModeMessage(val direction: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val stack = player.mainHandItem
        val item = stack.item
        if (item is InterceptorItem) item.changeTargetMode(player, stack, direction.coerceIn(-1, 1))
    }
}
