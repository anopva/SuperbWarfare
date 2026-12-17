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
 * Звук пролёта «Wing Drone» мимо игрока. Вызывается из тика сущности на клиенте.
 *
 * Файл пролёта длится 14 с, его пик (аппарат точно над слушателем) на 7-й секунде. Поэтому звук запускается не «когда аппарат
 * ближе N блоков», а так, чтобы пик пришёлся на момент максимального сближения: по скорости и положению считается время до
 * ближайшей точки траектории, и звук стартует, когда до неё остаётся около 7 с (с поправкой на тон). Раньше он стартовал за
 * секунду-две до пролёта, и его пик и затухание играли уже после того, как аппарат улетел: на слух звук дублировался.
 * Сам звук привязан к аппарату и двигается вместе с ним. Если аппарат появился слишком близко (до пролёта осталось меньше
 * 40% времени до пика), пролёт не играется: пик всё равно пришёлся бы на момент после пролёта, а вблизи хватает циклов двигателя.
 * Оператору, который смотрит через монитор, пролёт не проигрывается.
 */
object WingDroneFlybyClient {
    /** Звук играется, только если аппарат пролетит не дальше этого расстояния от игрока. */
    private const val FLYBY_RANGE = 45.0
    /** Длина файла 14 с (280 тиков) при тоне 1: пауза не меньше неё, чтобы два звука не накладывались. */
    private const val FLYBY_COOLDOWN_TICKS = 300

    /** Время от начала файла до его пика (7 с) в тиках при тоне 1. */
    private const val FLYBY_PEAK_TICKS = 140.0

    /** Звук играется, если до пика осталось не меньше этой доли от полного времени до пика. */
    private const val MIN_PEAK_FRACTION = 0.4

    /** Первые тики после схода с рельсы звук не играет, чтобы не срабатывать на старте рядом с пусковой. */
    private const val MIN_FLIGHT_TICKS = 20

    @JvmStatic
    fun tick(drone: WingDroneEntity) {
        val player = localPlayer ?: return
        if (drone.flybyCooldown > 0) drone.flybyCooldown--

        val previous = drone.lastPlayerDistance
        drone.lastPlayerDistance = player.distanceTo(drone).toDouble()

        if (previous < 0.0 || drone.flybyCooldown > 0) return
        if (drone.entityData.get(WingDroneEntity.FLIGHT_TICKS) < MIN_FLIGHT_TICKS) return
        if (isControlledBy(player, drone)) return

        val velocity = drone.deltaMovement
        val speedSq = velocity.lengthSqr()
        if (speedSq <= 0.3 * 0.3) return

        // Время (в тиках) до ближайшей точки траектории и расстояние в ней
        val offset = drone.position().subtract(player.position())
        val ticksToClosest = -offset.dot(velocity) / speedSq
        if (ticksToClosest <= 0.0) return
        val missDistance = offset.add(velocity.scale(ticksToClosest)).length()
        if (missDistance > FLYBY_RANGE) return

        val speed = Math.sqrt(speedSq)
        val pitch = Mth.clamp(0.85f + speed.toFloat() * 0.3f, 0.9f, 1.15f)
        val peakTicks = FLYBY_PEAK_TICKS / pitch
        if (ticksToClosest > peakTicks || ticksToClosest < peakTicks * MIN_PEAK_FRACTION) return

        drone.flybyCooldown = FLYBY_COOLDOWN_TICKS
        // Звук привязан к аппарату: двигается вместе с ним, а после взрыва или удаления затихает, а не доигрывает файл до конца
        Minecraft.getInstance().soundManager.play(
            WingDroneFlybySoundInstance(drone, ModSounds.WING_DRONE_FLYBY.get(), 2f, pitch)
        )
    }

    private fun isControlledBy(player: net.minecraft.world.entity.player.Player, drone: WingDroneEntity): Boolean {
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == drone.stringUUID
    }
}
