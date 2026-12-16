package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/**
 * Смена аппарата на клиенте. Выбор оператора (тепловизор, зум, авто-выравнивание, автопилот, положение подвеса и сглаживание камеры)
 * относится к конкретному аппарату и не должен переживать его: когда прежний аппарат пропал (взорван, удалён, снят с рельсы),
 * все эти состояния сбрасываются, и новый аппарат начинает с настроек по умолчанию.
 *
 * Не сбрасывается то, что игрок выбрал для самого монитора, а не для аппарата: дистанция внешней камеры.
 * Закрытие монитора при целом аппарате ничего не сбрасывает (оператор вернётся к тем же настройкам).
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneSessionClient {
    /** Последний летящий аппарат, к которому был привязан монитор. */
    private var lastDrone: WingDroneEntity? = null
    /** Лежал ли аппарат на пусковой в прошлый тик; сколько тиков назад он пропал с рельсы, а летящего нет (-1: не отсчитывается). */
    private var railHad = false
    private var railLossTicks = -1

    private const val RAIL_LOSS_GRACE_TICKS = 20

    private fun reset() {
        lastDrone = null
        railHad = false
        railLossTicks = -1
        WingDroneThermalClient.reset()
        WingDroneZoomHandler.reset()
        WingDroneControlClient.reset()
        WingDroneCameraClient.resetSession()
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val player = Minecraft.getInstance().player
        if (player == null) {
            lastDrone = null
            railHad = false
            railLossTicks = -1
            return
        }
        track(player)
    }

    private fun track(player: Player) {
        val previous = lastDrone
        if (previous != null && previous.isRemoved) {
            reset()
            return
        }
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return
        val flying = WingDroneMonitorItem.findWingDrone(player.level(), stack)?.takeIf { !it.isRemoved }
        if (flying != null) {
            lastDrone = flying
            railLossTicks = -1
        }
        val onRail = WingDroneMonitorItem.findLauncher(player.level(), stack)?.hasDrone() == true
        // Аппарат пропал с рельсы: либо взлетел (летящий появится в течение секунды), либо взорван или снят
        if (railHad && !onRail && flying == null) railLossTicks = 0
        railHad = onRail
        if (railLossTicks >= 0) {
            if (flying != null) {
                railLossTicks = -1
            } else if (++railLossTicks > RAIL_LOSS_GRACE_TICKS) {
                reset()
            }
        }
    }
}
