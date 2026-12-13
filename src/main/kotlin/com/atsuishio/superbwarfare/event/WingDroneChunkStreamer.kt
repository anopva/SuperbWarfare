package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.TicketType
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.ChunkPos
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Ваниль присылает клиенту чанки только вокруг самого игрока. Пока оператор смотрит в монитор «Wing Drone»,
 * здесь центр клиентского кэша чанков переносится на аппарат и ему досылаются чанки вокруг него.
 * После выхода из монитора центр возвращается к игроку и чанки вокруг него отправляются заново.
 *
 * Так же и с существами: ваниль присылает клиенту мобов и игроков только вокруг самого оператора. Пока он в мониторе,
 * сервер считает видимыми для него и тех, кто в радиусе досылаемых чанков вокруг аппарата (см. [isInDroneView],
 * его вызывает ChunkMapTrackedEntityMixin), а чанки вокруг аппарата держатся тикающими, чтобы мобы там двигались.
 */
@Mod.EventBusSubscriber
object WingDroneChunkStreamer {
    /** Радиус подгрузки вокруг аппарата, чанков (не больше дальности прорисовки сервера). */
    private const val MAX_RADIUS = 8

    private const val SEND_PER_TICK = 6
    private const val LOAD_PER_TICK = 24
    private const val RESTORE_PER_TICK = 40

    /** Как часто (в тиках) обновляется видимость существ для оператора и продлеваются билеты чанков. */
    private const val TRACK_REFRESH_TICKS = 10
    private const val HOLD_REFRESH_TICKS = 20

    private val TICKET: TicketType<Int> =
        TicketType.create("superbwarfare_wing_drone_view", Comparator<Int> { a, b -> a.compareTo(b) }, 40)

    /** Билет, который держит чанки вокруг аппарата загруженными и тикающими (мобы в них двигаются). */
    private val ENTITY_TICKET: TicketType<Int> =
        TicketType.create("superbwarfare_wing_drone_entities", Comparator<Int> { a, b -> a.compareTo(b) }, 40)

    private class Session(val player: ServerPlayer, val level: ServerLevel) {
        var center: Long? = null
        val sent = HashSet<Long>()
        var restore: ArrayDeque<Long>? = null

        /** Аппарат, на который сейчас смотрит оператор (null вне монитора). */
        var drone: WingDroneEntity? = null

        /** Радиус в чанках, в котором оператору видны существа вокруг аппарата; 0 = только вокруг самого оператора. */
        var entityRadius = 0
    }

    private val sessions = HashMap<UUID, Session>()

    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val players = event.server.playerList.players
        val viewDistance = event.server.playerList.viewDistance

        // Вышел, умер или сменил измерение: ваниль сама пришлёт ему всё заново
        sessions.values.removeIf { it.player !in players || it.player.serverLevel() !== it.level }

        val tick = event.server.tickCount
        for (player in players) {
            val drone = viewedDrone(player)
            var session = sessions[player.uuid]
            if (drone != null) {
                if (session == null) {
                    session = Session(player, player.serverLevel())
                    sessions[player.uuid] = session
                }
                session.restore = null
                val radius = min(viewDistance, MAX_RADIUS)
                val entityRadius = if (WingDroneConfig.ENTITY_STREAMING.get()) radius else 0
                val hadEntities = session.entityRadius > 0
                session.drone = drone
                session.entityRadius = entityRadius
                stream(session, drone.chunkPosition(), radius)
                if (entityRadius > 0) {
                    if (tick % HOLD_REFRESH_TICKS == 0 || !hadEntities) holdEntityChunks(session, drone.chunkPosition(), entityRadius)
                    if (tick % TRACK_REFRESH_TICKS == 0 || !hadEntities) refreshTracking(player)
                } else if (hadEntities) {
                    refreshTracking(player)
                }
            } else if (session != null) {
                if (session.drone != null) {
                    // Вышел из монитора: существа вдали от оператора ваниль уберёт при ближайшем пересчёте видимости
                    session.drone = null
                    session.entityRadius = 0
                    refreshTracking(player)
                }
                if (restore(session, viewDistance)) sessions.remove(player.uuid)
            }
        }
    }

    /**
     * Видит ли оператор это существо через монитор: он смотрит в монитор, существо в том же мире и в радиусе от аппарата
     * (не дальше дальности трекинга его типа), и это моб, игрок или техника. Вызывается из ChunkMapTrackedEntityMixin
     * при пересчёте видимости, только на серверном потоке.
     */
    @JvmStatic
    fun isInDroneView(player: ServerPlayer, entity: Entity): Boolean {
        val session = sessions[player.uuid] ?: return false
        val drone = session.drone ?: return false
        if (session.entityRadius <= 0 || drone.isRemoved) return false
        if (entity.level() !== session.level || drone.level() !== session.level) return false
        if (entity !is LivingEntity && entity !is VehicleEntity && !entity.isPassenger && !entity.isVehicle) return false
        val range = min(session.entityRadius, entity.type.clientTrackingRange()) * 16.0
        val dx = entity.x - drone.x
        val dz = entity.z - drone.z
        if (dx * dx + dz * dz > range * range) return false
        return entity.broadcastToPlayer(player)
    }

    /** Пересчитать видимость всех существ для игрока (так же, как при его движении). */
    private fun refreshTracking(player: ServerPlayer) {
        player.serverLevel().chunkSource.chunkMap.move(player)
    }

    /** Держит чанки вокруг аппарата загруженными и тикающими, иначе мобы там пропали бы или застыли. */
    private fun holdEntityChunks(session: Session, center: ChunkPos, radius: Int) {
        for (dx in -radius..radius) {
            for (dz in -radius..radius) {
                session.level.chunkSource.addRegionTicket(
                    ENTITY_TICKET, ChunkPos(center.x + dx, center.z + dz), 2, session.player.id, true
                )
            }
        }
    }

    private fun viewedDrone(player: ServerPlayer): WingDroneEntity? {
        if (!WingDroneConfig.CHUNK_STREAMING.get()) return null
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return null
        val tag = stack.tag ?: return null
        if (!tag.getBoolean(WingDroneMonitorItem.USING)) return null
        val id = tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE)
        val drone = EntityFindUtil.findEntity(player.serverLevel(), id) as? WingDroneEntity ?: return null
        return if (drone.isRemoved || drone.isMonitorShutdown()) null else drone
    }

    private fun setCenter(session: Session, center: ChunkPos) {
        if (session.center == center.toLong()) return
        session.center = center.toLong()
        session.player.connection.send(ClientboundSetChunkCacheCenterPacket(center.x, center.z))
    }

    private fun stream(session: Session, center: ChunkPos, radius: Int) {
        setCenter(session, center)
        session.sent.removeIf { max(abs(ChunkPos.getX(it) - center.x), abs(ChunkPos.getZ(it) - center.z)) > radius }

        var sent = 0
        var requested = 0
        // Кольцами от аппарата: ближние чанки первыми
        for (ring in 0..radius) {
            for (dx in -ring..ring) {
                for (dz in -ring..ring) {
                    if (max(abs(dx), abs(dz)) != ring) continue
                    val pos = ChunkPos(center.x + dx, center.z + dz)
                    if (pos.toLong() in session.sent) continue
                    // Билет загружает (и при необходимости генерирует) чанк; отправляем, когда он готов
                    session.level.chunkSource.addRegionTicket(TICKET, pos, 1, session.player.id)
                    if (sent < SEND_PER_TICK && send(session, pos)) {
                        session.sent.add(pos.toLong())
                        sent++
                    }
                    if (++requested >= LOAD_PER_TICK) return
                }
            }
        }
    }

    /** Возвращает клиенту чанки вокруг игрока. true, когда всё отправлено. */
    private fun restore(session: Session, viewDistance: Int): Boolean {
        val center = session.player.chunkPosition()
        setCenter(session, center)
        val queue = session.restore ?: ArrayDeque<Long>().also { queue ->
            val positions = ArrayList<ChunkPos>()
            for (dx in -viewDistance..viewDistance) {
                for (dz in -viewDistance..viewDistance) positions.add(ChunkPos(center.x + dx, center.z + dz))
            }
            positions.sortBy { max(abs(it.x - center.x), abs(it.z - center.z)) }
            positions.forEach { queue.add(it.toLong()) }
            session.restore = queue
        }
        repeat(RESTORE_PER_TICK) {
            val next = queue.removeFirstOrNull() ?: return true
            send(session, ChunkPos(next))
        }
        return queue.isEmpty()
    }

    private fun send(session: Session, pos: ChunkPos): Boolean {
        val chunk = session.level.chunkSource.getChunkNow(pos.x, pos.z) ?: return false
        session.player.connection.send(ClientboundLevelChunkWithLightPacket(chunk, session.level.lightEngine, null, null))
        return true
    }
}
