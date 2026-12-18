package com.atsuishio.superbwarfare.client.model.item

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemDisplayContext
import software.bernie.geckolib.constant.DataTickets
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.model.GeoModel

class InterceptorItemModel : GeoModel<InterceptorItem>() {
    override fun getModelResource(animatable: InterceptorItem): ResourceLocation = loc("geo/interceptor.geo.json")
    override fun getTextureResource(animatable: InterceptorItem): ResourceLocation = loc("textures/item/interceptor.png")
    override fun getAnimationResource(animatable: InterceptorItem): ResourceLocation =
        loc("animations/interceptor.animation.json")

    /** Кость root: покачивание, спринт и доставание как у пистолета (только первое лицо) */
    override fun setCustomAnimations(
        animatable: InterceptorItem,
        instanceId: Long,
        animationState: AnimationState<InterceptorItem>?
    ) {
        super.setCustomAnimations(animatable, instanceId, animationState)
        val root = animationProcessor.getBone("root") ?: return
        val ctx = animationState?.getData(DataTickets.ITEM_RENDER_PERSPECTIVE)
        if (ctx == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND || ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND) {
            InterceptorHandMotion.apply(root)
        } else {
            InterceptorHandMotion.reset(root)
        }
    }
}
