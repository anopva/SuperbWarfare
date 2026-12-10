package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import kotlinx.serialization.Serializable

/** Углы подвеса камеры (относительно корпуса): yaw вправо, pitch вниз. Нужны, чтобы остальные видели поворот камеры на модели. */
@Serializable
data class WingDroneCameraMessage(val yaw: Float, val pitch: Float) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return
        val tag = stack.tag ?: return
        if (!tag.getBoolean(WingDroneMonitorItem.LINKED)) return
        val id = tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE)
        if (id.isBlank() || id == "none") return
        val wingDrone = EntityFindUtil.findEntity(player.level(), id) as? WingDroneEntity ?: return
        wingDrone.acceptCamera(player.stringUUID, yaw, pitch)
    }
}
