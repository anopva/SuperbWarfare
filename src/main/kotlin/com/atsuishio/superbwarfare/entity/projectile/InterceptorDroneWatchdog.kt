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

    fun register(drone: InterceptorDroneEntity) {
        active.add(drone)
    }

    fun unregister(drone: InterceptorDroneEntity) {
        active.remove(drone)
    }

    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END || active.isEmpty()) return
        // проверка раз в полсекунды, нагрузка ничтожна
        if (event.server.tickCount % 10 != 0) return
        for (drone in active.toList()) {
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
