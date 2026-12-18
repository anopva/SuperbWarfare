package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.overlay.InterceptorLockOverlay
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import kotlinx.serialization.Serializable
import net.minecraft.network.chat.Component

@Serializable
data class InterceptorNoticeMessage(val kind: Int, val value: Int) : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        val prefix = "message.superbwarfare.interceptor."
        val text = when (kind) {
            LIMIT -> Component.translatable(prefix + "limit", value)
            MODE -> Component.translatable(prefix + "mode_changed",
                Component.translatable(InterceptorDroneEntity.targetModeKey(value)))
            EMPTY -> Component.translatable(prefix + "no_drone")
            CANCEL -> Component.translatable(prefix + "reload_cancelled")
            FAILED -> Component.translatable(prefix + "launch_failed")
            BLOCKED -> Component.translatable(prefix + "blocked")
            else -> return
        }
        if (kind == LIMIT || kind == FAILED || kind == BLOCKED) {
            com.atsuishio.superbwarfare.client.InterceptorLaunchPrediction.cancel()
        }
        InterceptorLockOverlay.showNotice(text, kind)
    }

    companion object {
        const val LIMIT = 1
        const val MODE = 2
        const val EMPTY = 3
        const val CANCEL = 4
        const val FAILED = 5
        const val BLOCKED = 6
    }
}
