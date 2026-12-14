package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable
import com.atsuishio.superbwarfare.tools.EntityFindUtil

@Serializable
data class WingDroneMovementMessage(val keys: Short, val pitch: Float, val roll: Float) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val stack = player.mainHandItem
        val monitorStacks = player.inventory.items.filter { it.item === ModItems.WING_DRONE_MONITOR.get() }
        val activeStack = if (stack.item === ModItems.WING_DRONE_MONITOR.get()) stack else null
        val candidate = activeStack ?: monitorStacks.firstOrNull {
            it.getOrCreateTag().getString(WingDroneMonitorItem.LINKED_WING_DRONE).isNotBlank()
        } ?: return
        val tag = candidate.tag ?: return
        if (!tag.getBoolean(WingDroneMonitorItem.LINKED)) return
        val hasInput = keys != 0.toShort() || pitch != 0f || roll != 0f
        if (hasInput && (candidate !== stack || !tag.getBoolean(WingDroneMonitorItem.USING))) return
        val id = tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE)
        if (id.isBlank() || id == "none") {
            // Аппарат ещё на направляющей: Ctrl/Shift меняют мощность двигателя пусковой
            if (candidate === stack && tag.getBoolean(WingDroneMonitorItem.USING)) {
                WingDroneMonitorItem.findLauncher(player.level(), stack)?.acceptRailInput(player, keys)
            }
            return
        }
        val wingDrone = EntityFindUtil.findEntity(player.level(), id) as? WingDroneEntity ?: return
        if (candidate !== stack || !tag.getBoolean(WingDroneMonitorItem.USING)) {
            // Выход из монитора: отпускаем клавиши и ручку, режимы не трогаем
            if (wingDrone.getController() == player.stringUUID) wingDrone.clearInput()
            return
        }
        wingDrone.acceptInput(player.stringUUID, keys, pitch, roll)
    }
}
