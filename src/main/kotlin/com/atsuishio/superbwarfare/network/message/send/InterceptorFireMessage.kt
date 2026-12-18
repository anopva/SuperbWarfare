package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload

/** ЛКМ с пусковой перехватчика в основной руке: сервер запускает дрон, а если пусковая пустая — начинает перезарядку. */
object InterceptorFireMessage : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val stack = player.mainHandItem
        val item = stack.item
        if (item !is InterceptorItem) return
        // tryFire не сработает на пустой пусковой, тогда пробуем перезарядить (tryReload сам проверяет, что пусковая пуста
        // и не перезаряжается, и что в инвентаре есть дрон)
        if (!item.tryFire(player.level(), player, stack)) item.tryReload(player, stack)
    }
}
