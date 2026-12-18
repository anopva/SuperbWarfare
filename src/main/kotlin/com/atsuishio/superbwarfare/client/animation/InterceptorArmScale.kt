package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.api.event.RenderPlayerArmEvent
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/**
 * Пусковая в первом лице уменьшена через display (InterceptorItem.FIRST_PERSON_SCALE), а вместе с ней уменьшились
 * бы и руки игрока (они рисуются внутри модели). Здесь рука возвращается к нормальному размеру: масштаб 1/FIRST_PERSON_SCALE вокруг
 * точки хвата (pivot кости Lefthand/Righthand), так что кисть остаётся на рукояти, а предплечье — обычной толщины,
 * как у пистолетов мода.
 *
 * [factor] выставляет InterceptorItemRenderer только на время вызова AnimationHelper.renderArms.
 */
@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE, value = [Dist.CLIENT])
object InterceptorArmScale {
    /** Обратный множитель к масштабу предмета; 1.0 — компенсация выключена */
    @JvmField
    var factor = 1.0f

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onRenderPlayerArm(event: RenderPlayerArmEvent) {
        val k = factor
        if (k == 1.0f) return
        val bone = event.bone
        val stack = event.stack
        val px = bone.pivotX / 16.0f
        val py = bone.pivotY / 16.0f
        val pz = bone.pivotZ / 16.0f
        stack.translate(px, py, pz)
        stack.scale(k, k, k)
        stack.translate(-px, -py, -pz)
    }
}
