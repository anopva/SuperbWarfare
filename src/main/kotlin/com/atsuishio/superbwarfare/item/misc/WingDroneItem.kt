package com.atsuishio.superbwarfare.item.misc

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Rarity
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity

/** Беспилотник «Wing Drone». Кладётся на направляющую пусковой правым кликом по развёрнутой установке. */
class WingDroneItem : Item(Properties().stacksTo(4).rarity(Rarity.UNCOMMON)) {
    /**
     * Запасной путь установки: ПКМ с аппаратом в руке, когда обычный клик по сущности не сработал (луч прошёл мимо узкого
     * хитбокса). Берётся пусковая, на коробку (весь хитбокс, до двух блоков) которой указывает взгляд; аппарат ставится так же,
     * как при клике по самой сущности.
     */
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        val launcher = WingDroneLauncherEntity.findForInstall(player)
            ?: return InteractionResultHolder.pass(stack)
        if (!level.isClientSide) launcher.tryInstallDrone(player, stack)
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide)
    }

    /**
     * Клик по блоку (земля, стена, что угодно рядом с пусковой). Срабатывает раньше обычного использования блока и на клиенте,
     * и на сервере. Если взгляд проходит через коробку пусковой (весь её хитбокс, до двух блоков от глаз) не дальше
     * точки клика по блоку (с небольшим запасом), аппарат ставится на пусковую; иначе всё как обычно. Так клик по земле под
     * рельсой не пропадает, а блок с окном (сундук, верстак) за пусковой не перехватывает установку.
     */
    override fun onItemUseFirst(stack: ItemStack, context: UseOnContext): InteractionResult {
        val player = context.player ?: return InteractionResult.PASS
        val clickedDist = player.eyePosition.distanceTo(context.clickLocation)
        val launcher = WingDroneLauncherEntity.findForInstall(player, clickedDist + 0.5)
            ?: return InteractionResult.PASS
        val level = context.level
        if (!level.isClientSide) launcher.tryInstallDrone(player, stack)
        return InteractionResult.sidedSuccess(level.isClientSide)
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
