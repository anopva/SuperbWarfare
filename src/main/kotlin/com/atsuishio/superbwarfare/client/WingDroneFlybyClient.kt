package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.sound.WingDroneFlybySoundInstance
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth

/**
 * Звук пролёта «Wing Drone» мимо игрока. Вызывается из тика сущности на клиенте: звук играет один раз,
 * когда аппарат приближается и оказывается ближе [FLYBY_RANGE] блоков, затем [FLYBY_COOLDOWN_TICKS] тиков пауза.
 * Оператору, который смотрит через монитор, пролёт не проигрывается.
 */
object WingDroneFlybyClient {
    private const val FLYBY_RANGE = 45.0
    private const val FLYBY_COOLDOWN_TICKS = 200

    /** Первые тики после схода с рельсы звук не играет, чтобы не срабатывать на старте рядом с пусковой. */
    private const val MIN_FLIGHT_TICKS = 20

    @JvmStatic
    fun tick(drone: WingDroneEntity) {
        val player = localPlayer ?: return
        if (drone.flybyCooldown > 0) drone.flybyCooldown--

        val distance = player.distanceTo(drone).toDouble()
        val previous = drone.lastPlayerDistance
        drone.lastPlayerDistance = distance

        if (previous < 0.0 || drone.flybyCooldown > 0) return
        if (drone.entityData.get(WingDroneEntity.FLIGHT_TICKS) < MIN_FLIGHT_TICKS) return
        if (isControlledBy(player, drone)) return

        val speed = drone.deltaMovement.length()
        if (distance < FLYBY_RANGE && distance < previous && speed > 0.3) {
            drone.flybyCooldown = FLYBY_COOLDOWN_TICKS
            // Звук привязан к аппарату: после взрыва или удаления он обрывается, а не доигрывает файл до конца
            Minecraft.getInstance().soundManager.play(
                WingDroneFlybySoundInstance(
                    drone, ModSounds.WING_DRONE_FLYBY.get(),
                    2f, Mth.clamp(0.85f + speed.toFloat() * 0.3f, 0.9f, 1.15f)
                )
            )
        }
    }

    private fun isControlledBy(player: net.minecraft.world.entity.player.Player, drone: WingDroneEntity): Boolean {
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == drone.stringUUID
    }
}
