package com.atsuishio.superbwarfare.entity.projectile

import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.concurrent.ConcurrentHashMap

/**
 * Сторож дронов-перехватчиков (сервер): удаляет дрон, который живёт дольше [InterceptorDroneEntity.maxLifeTicks]
 * по игровому времени. Нужен для дрона, замершего в нетикающем чанке: его tick() не вызывается, таймер поиска
 * не идёт, дрон не падает и не пропадает, а у владельца бесконечно висит «ПОИСК ЦЕЛИ».
 * Удаление отправляет клиентам пакет удаления сущности, и HUD гаснет.
 */
@Mod.EventBusSubscriber
object InterceptorDroneWatchdog {
    private val active: MutableSet<InterceptorDroneEntity> = ConcurrentHashMap.newKeySet()

    @SubscribeEvent
    fun onServerStopped(event: net.minecraftforge.event.server.ServerStoppedEvent) {
        active.clear()
    }

    fun register(drone: InterceptorDroneEntity) {
        active.add(drone)
    }

    fun unregister(drone: InterceptorDroneEntity) {
        active.remove(drone)
    }

    // The existing set spans all dimensions. No level queries or intermediate lists.
    fun atLimit(player: net.minecraft.server.level.ServerPlayer, limit: Int): Boolean {
        if (limit <= 0 || active.size < limit) return false
        var count = 0
        for (drone in active) {
            if (drone.isAlive && drone.owner === player) {
                count++
                if (count >= limit) return true
            }
        }
        return false
    }

    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END || active.isEmpty()) return
        // проверка раз в полсекунды, нагрузка ничтожна
        if (event.server.tickCount % 10 != 0) return
        for (drone in active) {
            if (drone.isRemoved) {
                active.remove(drone)
                continue
            }
            if (drone.spawnGameTime < 0) continue
            if (drone.level().gameTime - drone.spawnGameTime > drone.maxLifeTicks) {
                active.remove(drone)
                drone.discard()
            }
        }
    }
}
