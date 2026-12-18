package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.init.ModItems
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.core.`object`.PlayState

/**
 * Пустая пусковая дрона-перехватчика (сам «пистолетик» без дрона): та же модель, поза рук и покачивание, что у
 * [InterceptorItem]. Стрелять нечем; по R заряжается дроном из инвентаря и превращается в заряженный [ModItems.INTERCEPTOR].
 */
open class InterceptorLauncherItem : InterceptorItem() {

    override fun isEmpty(stack: ItemStack): Boolean = true

    override fun predicate(state: AnimationState<InterceptorItem>): PlayState {
        val stack = state.getData(software.bernie.geckolib.constant.DataTickets.ITEMSTACK)
        if (stack != null && isReloading(stack)) {
            return state.setAndContinue(
                RawAnimation.begin().thenPlay("animation.interceptor.reload").thenLoop("animation.interceptor.idle")
            )
        }
        // Дрона нет: дрон скрыт, пусковая слегка покачивается
        return state.setAndContinue(RawAnimation.begin().thenLoop("animation.interceptor.launched"))
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> =
        InteractionResultHolder.pass(player.getItemInHand(hand))

    /** Готово: в руке теперь заряженная пусковая */
    override fun finishReload(player: Player, stack: ItemStack) {
        val loaded = ItemStack(ModItems.INTERCEPTOR.get())
        // режим выбора цели не должен сбрасываться при перезарядке
        stack.tag?.takeIf { it.contains(TAG_TARGET_MODE) }?.let {
            loaded.orCreateTag.putInt(TAG_TARGET_MODE, it.getInt(TAG_TARGET_MODE))
        }
        player.setItemInHand(InteractionHand.MAIN_HAND, loaded)
    }
}
