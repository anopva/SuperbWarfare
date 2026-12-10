package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component

/**
 * Запуск аппарата с пусковой прямо из режима монитора (клавиша «Wing Drone: запуск», по умолчанию пробел).
 * В режиме монитора все клики игрока заблокированы (WingDroneInputLockClient), поэтому ключом по пусковой запустить нельзя.
 */
object WingDroneLaunchMessage : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return
        val tag = stack.tag ?: return
        if (!tag.getBoolean(WingDroneMonitorItem.LINKED) || !tag.getBoolean(WingDroneMonitorItem.USING)) return
        val launcher = WingDroneMonitorItem.findLauncher(player.level(), stack) ?: return
        if (!launcher.canBeControlledBy(player)) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.engine_off").withStyle(ChatFormatting.RED), true
            )
            return
        }
        launcher.launchFromMonitor(player)
    }
}
