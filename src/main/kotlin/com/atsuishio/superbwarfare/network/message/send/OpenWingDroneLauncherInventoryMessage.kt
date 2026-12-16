package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.tools.TraceTool

/** Shift+E при взгляде на пусковую «Wing Drone» (аппарат на рельсе не нужен): открыть инвентарь пусковой (батареи и прочее). */
object OpenWingDroneLauncherInventoryMessage : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val launcher = WingDroneLauncherEntity.fromTrace(TraceTool.findLookingEntity(player, 6.0)) ?: return
        if (!launcher.isDeployed()) return
        launcher.openInventory(player)
    }
}
