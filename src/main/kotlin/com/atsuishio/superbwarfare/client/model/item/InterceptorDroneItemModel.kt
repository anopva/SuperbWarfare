package com.atsuishio.superbwarfare.client.model.item

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.item.misc.InterceptorDroneItem
import net.minecraft.resources.ResourceLocation
import software.bernie.geckolib.model.GeoModel

/** Та же модель и текстура, что у пусковой: пусковую прячет анимация drone_only */
class InterceptorDroneItemModel : GeoModel<InterceptorDroneItem>() {
    override fun getModelResource(animatable: InterceptorDroneItem): ResourceLocation = loc("geo/interceptor.geo.json")
    override fun getTextureResource(animatable: InterceptorDroneItem): ResourceLocation =
        loc("textures/item/interceptor.png")

    override fun getAnimationResource(animatable: InterceptorDroneItem): ResourceLocation =
        loc("animations/interceptor.animation.json")
}
