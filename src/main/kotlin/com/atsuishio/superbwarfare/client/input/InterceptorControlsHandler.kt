package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.message.send.InterceptorFireMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.notInGame
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import com.mojang.blaze3d.platform.InputConstants
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.player.PlayerInteractEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import kotlin.math.exp

/**
 * Управление пусковой перехватчика: ЛКМ — выстрел (на пустой пусковой — перезарядка), ПКМ (удерживать) — прицеливание.
 *
 * Кнопки ловятся ТАК ЖЕ, как у оружия мода (ClickEventHandler): на [InputEvent.MouseButton.Pre] по клавишам
 * [ModKeyMappings.FIRE] / [ModKeyMappings.HOLD_ZOOM], событие отменяется, чтобы ваниль не била/не ломала/не использовала.
 * Раньше выстрел шёл через InteractionKeyMappingTriggered, который ваниль вызывает только после своих проверок
 * (missTime, hitResult, isHandsBusy), поэтому ЛКМ срабатывал не всегда.
 */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorControlsHandler {
    /** Во сколько раз max приближается обзор при прицеливании (1.0 + ZOOM = 1.6x) */
    private const val ZOOM = 0.6

    /** 0.0 — не целится, 1.0 — прицелился полностью (по нему же двигается модель, см. InterceptorHandMotion.apply) */
    @JvmStatic
    var aimProgress = 0.0
        private set

    /** Удерживается ли кнопка прицеливания (выставляем сами, т.к. событие кнопки отменено и ванильный keyUse не нажимается) */
    private var aiming = false

    private fun heldInterceptor(): InterceptorItem? = localPlayer?.mainHandItem?.item as? InterceptorItem

    private fun matches(key: InputConstants.Key, button: Int) =
        key.type == InputConstants.Type.MOUSE && key.value == button

    @JvmStatic
    @SubscribeEvent(priority = EventPriority.HIGH)
    fun onMouseButton(event: InputEvent.MouseButton.Pre) {
        if (notInGame) return
        val player = localPlayer ?: return
        if (player.isSpectator) return

        // отпускание: сбрасываем прицеливание независимо от того, что в руке
        if (event.action == InputConstants.RELEASE) {
            if (aiming && matches(ModKeyMappings.HOLD_ZOOM.key, event.button)) {
                aiming = false
                event.isCanceled = true
            }
            return
        }
        if (event.action != InputConstants.PRESS) return

        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem ?: return
        if (player.hasEffect(ModMobEffects.SHOCK.get())) return

        if (matches(ModKeyMappings.FIRE.key, event.button)) {
            // ЛКМ: вместо удара/ломания блока — выстрел (или перезарядка, если пусковая пуста)
            event.isCanceled = true
            // заряжена -> выстрел; пустая -> сервер сам начнёт перезарядку (как по R)
            if (item.tryFire(player.level(), player, stack) || item.canStartReload(stack)) {
                sendPacketToServer(InterceptorFireMessage)
            }
        } else if (matches(ModKeyMappings.HOLD_ZOOM.key, event.button)) {
            // ПКМ: только прицеливание, взаимодействия с блоками и сущностями не нужны
            event.isCanceled = true
            aiming = true
        }
    }

    /** Подстраховка: сменили предмет / открыли меню — прицеливание выключается */
    @JvmStatic
    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (aiming && (heldInterceptor() == null || mc.screen != null)) aiming = false
    }

    /** Запасной путь (другие моды, клавиши не на мыши): ванильные действия кнопок с пусковой в руке всё равно отключены */
    @JvmStatic
    @SubscribeEvent
    fun onInteractionKey(event: InputEvent.InteractionKeyMappingTriggered) {
        if (heldInterceptor() == null) return
        if (event.isAttack || event.isUseItem) {
            event.isCanceled = true
            event.setSwingHand(false)
        }
    }

    /** Удерживаемая ЛКМ не должна начинать ломать блок */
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

        val held = heldInterceptor()
        // во время перезарядки руки заняты — прицеливание не работает (как у пистолетов без ZOOM_RELOAD)
        val reloading = held != null && InterceptorItem.isReloading(player.mainHandItem)
        val target = if (held != null && aiming && !reloading && mc.screen == null) 1.0 else 0.0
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
