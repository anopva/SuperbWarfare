package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.client.renderer.item.WingDroneLauncherItemRenderer
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer
import net.minecraftforge.client.extensions.common.IClientItemExtensions
import java.util.function.Consumer
import net.minecraft.ChatFormatting
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Rarity
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level

class WingDroneLauncherDeployerItem : AbstractDeployerItem(Properties().rarity(Rarity.RARE)) {
    /** 3D-модель предмета вместо плоской иконки (только клиент). */
    override fun initializeClient(consumer: Consumer<IClientItemExtensions?>) {
        super.initializeClient(consumer)
        consumer.accept(object : IClientItemExtensions {
            private var renderer: BlockEntityWithoutLevelRenderer? = null

            override fun getCustomRenderer(): BlockEntityWithoutLevelRenderer {
                if (renderer == null) {
                    renderer = WingDroneLauncherItemRenderer(mc.blockEntityRenderDispatcher, mc.entityModels)
                }
                return renderer!!
            }
        })
    }

    override fun spawnDeployedEntity(
        level: Level,
        player: Player
    ): Entity {
        return WingDroneLauncherEntity(level, placementYaw(player))
    }

    /**
     * Направление установки округляется до ближайшей стороны света. Основание стоит в центре клетки, а рельса (длина 2,46 блока)
     * выступает вперёд на 2,25 блока. Под любым другим углом повёрнутая установка задевает соседние клетки с обеих сторон
     * и требует 3x3; ровно по оси ей хватает полосы 1x3 (своя клетка и две перед ней). Рельсу потом можно навести куда угодно (Shift + ПКМ).
     */
    private fun placementYaw(player: Player): Float =
        net.minecraft.util.Mth.wrapDegrees(Math.round(player.yRot / 90f) * 90f)

    /**
     * Перед установкой проверяем место тем же расчётом позиции, что и AbstractDeployerItem: если основание или рельса
     * (в сложенном или рабочем положении) войдут в блоки, установка не ставится и предмет остаётся в руке.
     */
    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        val player = context.player
        if (level is ServerLevel && player != null) {
            val clickedPos = context.clickedPos
            val face = context.clickedFace
            val pos = if (level.getBlockState(clickedPos).getCollisionShape(level, clickedPos).isEmpty) {
                clickedPos
            } else {
                clickedPos.relative(face)
            }
            val probe = WingDroneLauncherEntity(level, placementYaw(player))
            probe.setPos(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
            val yOffset = getYOffset(level, pos, clickedPos != pos && face == Direction.UP, probe.boundingBox)
            probe.moveTo(pos.x + 0.5, pos.y + yOffset, pos.z + 0.5)
            if (!probe.isPlacementClear()) {
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.wing_drone_launcher.no_space").withStyle(ChatFormatting.RED),
                    true
                )
                return InteractionResult.FAIL
            }
        }
        return super.useOn(context)
    }

    override fun appendHoverText(
        pStack: ItemStack,
        pLevel: Level?,
        pTooltipComponents: MutableList<Component>,
        pIsAdvanced: TooltipFlag
    ) {
        pTooltipComponents.add(
            Component.translatable("des.superbwarfare.wing_drone_launcher_deployer").withStyle(ChatFormatting.GRAY)
        )
    }
}
