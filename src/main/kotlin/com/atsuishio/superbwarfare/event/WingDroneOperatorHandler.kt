package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.UUID

/**
 * Оператор «Wing Drone» для остальных игроков: пока монитор включён, его персонаж просто стоит на месте,
 * как у оператора FPV-дрона. Поза, поворот тела и головы, бег и приседание фиксируются на сервере, поэтому
 * другие игроки не видят ни поворотов головы, ни движений оператора, даже если клиент прислал что-то другое.
 *
 * Работает в конце серверного тика (после обработки пакетов игроков и до того, как в следующем тике
 * сущности рассылают свои состояния наблюдателям).
 */
@Mod.EventBusSubscriber
object WingDroneOperatorHandler {
    /** Взгляд оператора в момент включения монитора: курс и тангаж. Совпадает с якорем WingDroneCameraClient. */
    private val anchors = HashMap<UUID, FloatArray>()

    @JvmStatic
    fun isOperating(player: Player): Boolean {
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
    }

    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val players = event.server.playerList.players
        if (players.isEmpty()) {
            anchors.clear()
            return
        }
        val online = HashSet<UUID>()
        for (player in players) {
            online.add(player.uuid)
            if (!isOperating(player)) {
                anchors.remove(player.uuid)
                continue
            }
            hold(player)
        }
        anchors.keys.retainAll(online)
    }

    private fun hold(player: ServerPlayer) {
        val anchor = anchors.getOrPut(player.uuid) { floatArrayOf(player.yRot, player.xRot.coerceIn(-60f, 60f)) }
        val yaw = anchor[0]
        val pitch = anchor[1]

        // Персонаж стоит: без бега, приседания и взмахов рукой
        if (player.isSprinting) player.isSprinting = false
        if (player.isShiftKeyDown) player.isShiftKeyDown = false
        player.swinging = false
        player.swingTime = 0
        player.attackAnim = 0f

        // Курс, тангаж, голова и тело не меняются, пока оператор смотрит в монитор
        player.yRot = yaw
        player.xRot = pitch
        player.yHeadRot = yaw
        player.yBodyRot = yaw
    }
}
