package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.VehicleKeyItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.tools.SoundTool
import com.atsuishio.superbwarfare.tools.TraceTool
import kotlinx.serialization.Serializable

/** Shift + колесо мыши: изменить угол подъёма направляющей пусковой «Wing Drone». */
@Serializable
data class AdjustWingDroneLauncherAngleMessage(val scroll: Double) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        if (!scroll.isFinite()) return
        val player = sender()
        val launcher = WingDroneLauncherEntity.fromTrace(TraceTool.findLookingEntity(player, 6.0)) ?: return
        if (!launcher.isDeployed()) return
        // Замок транспорта: закрытую установку можно наводить только с ключом в руке (как Shift + ПКМ через interact() базы)
        if (launcher.locked && player.mainHandItem.item !is VehicleKeyItem) return

        launcher.adjustPitch((0.5 * scroll).toFloat())

        SoundTool.playLocalSound(player, ModSounds.ADJUST_FOV.get(), 1f, 0.7f)
    }
}
