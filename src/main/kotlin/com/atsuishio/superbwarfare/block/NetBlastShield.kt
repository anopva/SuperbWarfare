package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.init.ModBlocks
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.event.level.ExplosionEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import kotlin.math.ceil
import kotlin.math.max

/**
 * Anti-drone nets behave like a wall for explosions: blast damage to entities and blocks behind a net
 * is stopped, and the net that absorbed the blast is destroyed by it.
 */
object NetBlastShield {
    private const val MAX_SCAN_RADIUS = 12.0

    @SubscribeEvent
    fun onDetonate(event: ExplosionEvent.Detonate) {
        val level = event.level
        if (level.isClientSide) return
        val center = event.explosion.position
        val origin = BlockPos.containing(center)
        val blocks = event.affectedBlocks
        val entities = event.affectedEntities

        var radius = 0.0
        for (pos in blocks) radius = max(radius, center.distanceTo(Vec3.atCenterOf(pos)))
        for (entity in entities) radius = max(radius, center.distanceTo(entity.boundingBox.center))
        radius = radius.coerceIn(3.0, MAX_SCAN_RADIUS)

        val destroyed = LinkedHashSet<BlockPos>()

        val shieldedEntities = entities.filter { entity ->
            val hit = firstNet(level, center, entity.boundingBox.center, origin, BlockPos.containing(entity.boundingBox.center))
            if (hit != null) destroyed.add(hit)
            hit != null
        }
        entities.removeAll(shieldedEntities.toSet())

        val shieldedBlocks = blocks.filter { pos ->
            val hit = firstNet(level, center, Vec3.atCenterOf(pos), origin, pos)
            if (hit != null) destroyed.add(hit)
            hit != null
        }
        blocks.removeAll(shieldedBlocks.toSet())

        // Nets inside the blast that nothing sits behind are torn apart as well.
        val r = Math.ceil(radius).toInt()
        for (pos in BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
            if (pos.distToCenterSqr(center) > radius * radius) continue
            if (!level.hasChunkAt(pos) || !level.getBlockState(pos).`is`(ModBlocks.ANTI_DRONE_NET.get())) continue
            if (pos == origin) continue
            if (firstNet(level, center, Vec3.atCenterOf(pos), origin, pos) == null) destroyed.add(pos.immutable())
        }

        for (pos in destroyed) if (!blocks.contains(pos)) blocks.add(pos)
    }

    // The net nearest to the blast on the way to the target, ignoring the blast's own cell and the target's cell.
    private fun firstNet(level: Level, from: Vec3, to: Vec3, ignoreA: BlockPos, ignoreB: BlockPos): BlockPos? {
        val net = ModBlocks.ANTI_DRONE_NET.get()
        val steps = max(1, ceil(from.distanceTo(to) * 4.0).toInt())
        var last: BlockPos? = null
        for (i in 0..steps) {
            val pos = BlockPos.containing(from.lerp(to, i.toDouble() / steps))
            if (pos == last) continue
            last = pos
            if (pos == ignoreA || pos == ignoreB || !level.hasChunkAt(pos)) continue
            if (level.getBlockState(pos).`is`(net)) return pos.immutable()
        }
        return null
    }
}
