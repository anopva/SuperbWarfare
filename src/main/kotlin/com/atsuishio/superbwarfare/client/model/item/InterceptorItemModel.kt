package com.atsuishio.superbwarfare.client.model.item

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import net.minecraft.resources.ResourceLocation
import software.bernie.geckolib.model.GeoModel

class InterceptorItemModel : GeoModel<InterceptorItem>() {
    override fun getModelResource(animatable: InterceptorItem): ResourceLocation = loc("geo/interceptor.geo.json")
    override fun getTextureResource(animatable: InterceptorItem): ResourceLocation = loc("textures/item/interceptor_empty.png")
    override fun getAnimationResource(animatable: InterceptorItem): ResourceLocation =
        loc("animations/interceptor.animation.json")
}
