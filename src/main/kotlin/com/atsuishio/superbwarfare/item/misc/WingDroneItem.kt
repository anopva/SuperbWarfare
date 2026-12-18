package com.atsuishio.superbwarfare.item.misc

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Rarity
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity

/** Беспилотник «Wing Drone». Кладётся на направляющую пусковой правым кликом по развёрнутой установке. */
class WingDroneItem : Item(Properties().stacksTo(16).rarity(Rarity.UNCOMMON)) {
    /**
     * Запасной путь установки (ПКМ с аппаратом): берётся пусковая, в хитбокс которой (вся коробка, до трёх блоков) попадает взгляд
     * и перед которой нет блоков. Клик по блоку рядом или в воздух аппарат не ставит.
     */
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        val launcher = WingDroneLauncherEntity.findForInstall(player)
        if (launcher == null) {
            if (WingDroneLauncherEntity.INSTALL_DEBUG) {
                WingDroneLauncherEntity.installFailReason(player)?.let {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(it), true)
                }
            }
            return InteractionResultHolder.pass(stack)
        }
        if (!level.isClientSide) launcher.tryInstallDrone(player, stack)
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide)
    }

    override fun appendHoverText(
        pStack: ItemStack,
        pLevel: Level?,
        pTooltipComponents: MutableList<Component>,
        pIsAdvanced: TooltipFlag
    ) {
        pTooltipComponents.add(
            Component.translatable("des.superbwarfare.wing_drone").withStyle(ChatFormatting.GRAY)
        )
        // Заряд, оставшийся в баке, когда аппарат сняли с рельсы (NBT Energy)
        pStack.tag?.takeIf { it.contains("Energy") }?.let {
            pTooltipComponents.add(
                Component.translatable("des.superbwarfare.wing_drone.energy", it.getInt("Energy")).withStyle(ChatFormatting.GOLD)
            )
        }
    }
}
