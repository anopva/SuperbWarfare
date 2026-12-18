package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.InterceptorSpinSoundClient
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.tools.mc
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.player.Player

@Serializable
data class InterceptorSpinMessage(val playerId: Int) : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        val player = mc.level?.getEntity(playerId) as? Player ?: return
        val listener = mc.player ?: return
        if (player !== listener && listener.distanceToSqr(player) <= 40.0 * 40.0) {
            InterceptorSpinSoundClient.start(player)
        }
    }
}
