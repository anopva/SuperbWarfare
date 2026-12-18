package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.message.send.InterceptorFireMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.entity.player.PlayerInteractEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import kotlin.math.exp

/**
 * Управление пусковой перехватчика: ЛКМ — выстрел (на пустой пусковой — перезарядка), ПКМ (удерживать) — прицеливание (приближение).
 * Обычные действия кнопок (удар, ломание блоков, использование предмета) с этой пусковой в основной руке отключены.
 */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorControlsHandler {
    /** Во сколько раз max приближается обзор при прицеливании (1.0 + ZOOM = 1.6x) */
    private const val ZOOM = 0.6

    /** 0.0 — не целится, 1.0 — прицелился полностью */
    @JvmStatic
    var aimProgress = 0.0
        private set

    private fun holdsInterceptor(): Boolean = localPlayer?.mainHandItem?.item is InterceptorItem

    @JvmStatic
    @SubscribeEvent
    fun onInteractionKey(event: InputEvent.InteractionKeyMappingTriggered) {
        val player = localPlayer ?: return
        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem ?: return

        if (event.isAttack) {
            // ЛКМ: вместо удара/ломания блока — выстрел (или перезарядка, если пусковая пуста)
            event.isCanceled = true
            event.setSwingHand(false)
            // заряжена -> выстрел; пустая -> сервер сам начнёт перезарядку (как по R)
            if (item.tryFire(player.level(), player, stack) || item.canStartReload(stack)) sendPacketToServer(InterceptorFireMessage)
        } else if (event.isUseItem) {
            // ПКМ: только прицеливание, взаимодействия с блоками и сущностями не нужны
            event.isCanceled = true
            event.setSwingHand(false)
        }
    }

    /** Удерживаемая ЛКМ не должна начинать ломать блок (continueAttack обходит событие выше) */
    @JvmStatic
    @SubscribeEvent
    fun onLeftClickBlock(event: PlayerInteractEvent.LeftClickBlock) {
        if (!event.level.isClientSide || event.entity !== localPlayer) return
        if (event.entity.mainHandItem.item is InterceptorItem) event.isCanceled = true
    }

    /** Плавное приближение при удержании ПКМ (только для мира: руку приближать не нужно) */
    @JvmStatic
    @SubscribeEvent
    fun onComputeFov(event: ViewportEvent.ComputeFov) {
        val player = localPlayer ?: return
        if (event.camera.entity !== player || !event.usedConfiguredFov()) return

        val aiming = holdsInterceptor() && mc.screen == null && mc.options.keyUse.isDown
        val target = if (aiming) 1.0 else 0.0
        val k = 0.8 * mc.deltaFrameTime.toDouble()
        aimProgress += (target - aimProgress) * (1.0 - exp(-k.coerceAtLeast(0.0)))
        if (aimProgress < 0.001) {
            aimProgress = 0.0
            return
        }
        // smoothstep, чтобы начало и конец приближения были мягкими
        val t = aimProgress * aimProgress * (3.0 - 2.0 * aimProgress)
        event.fov = event.fov / (1.0 + ZOOM * t)
    }
}
