package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.client.renderer.item.InterceptorDroneItemRenderer
import net.minecraft.ChatFormatting
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import net.minecraft.world.item.Item
import net.minecraftforge.client.extensions.common.IClientItemExtensions
import software.bernie.geckolib.animatable.GeoItem
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.util.GeckoLibUtil
import java.util.function.Consumer

/**
 * Дрон-перехватчик как предмет (боеприпас для пусковой): 3D-модель одного дрона без пусковой
 * (та же модель interceptor.geo.json, пусковая скрыта анимацией `animation.interceptor.drone_only`).
 */
open class InterceptorDroneItem : Item(Properties().stacksTo(32)), GeoItem {
    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    override fun appendHoverText(stack: ItemStack, level: Level?, list: MutableList<Component>, flag: TooltipFlag) {
        super.appendHoverText(stack, level, list, flag)
        list.add(Component.translatable("tooltip.superbwarfare.interceptor_drone.ammo").withStyle(ChatFormatting.GRAY))
        list.add(Component.translatable("tooltip.superbwarfare.interceptor_drone.reload").withStyle(ChatFormatting.DARK_GRAY))
    }

    override fun initializeClient(consumer: Consumer<IClientItemExtensions>) {
        super.initializeClient(consumer)
        consumer.accept(object : IClientItemExtensions {
            private val renderer: BlockEntityWithoutLevelRenderer = InterceptorDroneItemRenderer()

            override fun getCustomRenderer(): BlockEntityWithoutLevelRenderer = renderer
        })
    }

    override fun registerControllers(data: AnimatableManager.ControllerRegistrar) {
        data.add(AnimationController(this, "controller", 0) {
            it.setAndContinue(RawAnimation.begin().thenLoop("animation.interceptor.drone_only"))
        })
    }

    override fun getAnimatableInstanceCache(): AnimatableInstanceCache = cache
}
