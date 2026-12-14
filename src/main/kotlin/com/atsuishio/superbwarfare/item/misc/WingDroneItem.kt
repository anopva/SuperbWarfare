package com.atsuishio.superbwarfare.item.misc

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Rarity
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level

/** Беспилотник «Wing Drone». Кладётся на направляющую пусковой правым кликом по развёрнутой установке. */
class WingDroneItem : Item(Properties().stacksTo(4).rarity(Rarity.UNCOMMON)) {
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
