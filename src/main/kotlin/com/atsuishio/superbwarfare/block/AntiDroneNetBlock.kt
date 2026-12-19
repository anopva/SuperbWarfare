package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.core.Direction
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.pathfinder.PathComputationType
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.IntegerProperty
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.EntityCollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape

class AntiDroneNetBlock : Block(
    BlockBehaviour.Properties.of().strength(0.5f, 0.6f).sound(Blocks.IRON_BARS.defaultBlockState().soundType)
        .noOcclusion().dynamicShape()
        .isSuffocating { _, _, _ -> false }
        .isViewBlocking { _, _, _ -> false }
) {
    init {
        registerDefaultState(stateDefinition.any().setValue(WEAR, 0).setValue(FACE, Direction.UP).setValue(WIRE_AXIS, Direction.Axis.X))
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(WEAR, FACE, WIRE_AXIS)
    }

    override fun getStateForPlacement(context: BlockPlaceContext): BlockState {
        // The coil runs across the player's view. Impact direction never changes its axis.
        val axis = if (context.horizontalDirection.axis == Direction.Axis.Z) Direction.Axis.X else Direction.Axis.Z
        return defaultBlockState().setValue(WIRE_AXIS, axis)
    }

    // Keep the solid collision used by vehicles separate from all light and AO queries.
    override fun getLightBlock(state: BlockState, level: BlockGetter, pos: BlockPos): Int = 0

    override fun propagatesSkylightDown(state: BlockState, level: BlockGetter, pos: BlockPos): Boolean = true

    override fun getShadeBrightness(state: BlockState, level: BlockGetter, pos: BlockPos): Float = 1.0f

    override fun getOcclusionShape(state: BlockState, level: BlockGetter, pos: BlockPos): VoxelShape =
        Shapes.empty()

    override fun skipRendering(state: BlockState, adjacent: BlockState, side: Direction): Boolean =
        // Suppress a duplicate end winding only for matching parallel neighbours.
        (adjacent.block === this && adjacent.getValue(WIRE_AXIS) == state.getValue(WIRE_AXIS)) ||
            adjacent.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) ||
            super.skipRendering(state, adjacent, side)

    override fun onProjectileHit(level: Level, state: BlockState, hit: BlockHitResult, projectile: Projectile) {
        if (!level.isClientSide) strain(level, hit.blockPos, hit.direction)
    }

    companion object {
        val WEAR: IntegerProperty = IntegerProperty.create("wear", 0, 3)
        val FACE = BlockStateProperties.FACING
        val WIRE_AXIS = BlockStateProperties.HORIZONTAL_AXIS

        fun tear(level: Level, pos: BlockPos) {
            if (level.isClientSide || level.getBlockState(pos).block !is AntiDroneNetBlock) return
            level.destroyBlock(pos, false)
        }

        fun strain(level: Level, pos: BlockPos, face: Direction) {
            if (level.isClientSide) return
            val state = level.getBlockState(pos)
            if (state.block !is AntiDroneNetBlock) return
            val wear = state.getValue(WEAR)
            if (wear >= 3) {
                tear(level, pos)
            } else {
                level.setBlock(pos, state.setValue(WEAR, wear + 1).setValue(FACE, face), Block.UPDATE_ALL)
            }
        }
    }

    override fun isPathfindable(
        state: BlockState, level: BlockGetter, pos: BlockPos, type: PathComputationType
    ): Boolean = type == PathComputationType.LAND || type == PathComputationType.AIR

    override fun entityInside(state: BlockState, level: Level, pos: BlockPos, entity: Entity) {
        if (entity is Player || entity is Mob) {
            // Use vanilla web movement on both client and server, keeping the actual net state.
            Blocks.COBWEB.entityInside(state, level, pos, entity)
        }
    }

    override fun getCollisionShape(
        state: BlockState, level: BlockGetter, pos: BlockPos, context: CollisionContext
    ): VoxelShape = when ((context as? EntityCollisionContext)?.entity) {
        is Player, is Mob, is WingDroneEntity -> Shapes.empty()
        else -> Shapes.block()
    }
}
