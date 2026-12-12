package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.MovementInputUpdateEvent
import net.minecraftforge.client.event.RenderHandEvent
import net.minecraftforge.client.event.RenderGuiOverlayEvent
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/**
 * Пока монитор «Wing Drone» включён, игрок не управляется и ни с чем не взаимодействует:
 * нет ходьбы, прыжка, приседания, бега, удара/ломания блоков, выбора блока, смены слота,
 * выбрасывания, смены рук и инвентаря. Единственное действие - ПКМ, которая выключает монитор
 * (всегда, даже если прицел игрока смотрит на блок или сущность).
 * Сами клавиши (WASD, Ctrl, Shift) по-прежнему читаются WingDroneControlClient напрямую,
 * поэтому управление дроном не затрагивается. FPV-монитор этот код не трогает.
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneInputLockClient {
    /** ПКМ уже сработала в текущем нажатии: повторы зажатой клавиши (каждые 4 тика) игнорируются. */
    private var useLatched = false

    /** Слот хотбара, который был выбран при включении монитора (-1, пока монитор выключен). */
    private var lockedSlot = -1

    @JvmStatic
    fun isMonitorActive(player: Player?): Boolean {
        if (player == null) return false
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        // Камера включена и на летящем аппарате, и на аппарате, который лежит на пусковой: игрок блокируется в обоих случаях
        return tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
    }

    /** Обнуляет движение сразу после чтения клавиатуры: без хода вперёд бег не включается. */
    @SubscribeEvent
    fun onMovementInput(event: MovementInputUpdateEvent) {
        val player = event.entity as? Player ?: return
        if (!isMonitorActive(player)) return
        val input = event.input
        input.up = false
        input.down = false
        input.left = false
        input.right = false
        input.jumping = false
        input.shiftKeyDown = false
        input.forwardImpulse = 0f
        input.leftImpulse = 0f
        if (player.isSprinting) player.isSprinting = false
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        val mc = Minecraft.getInstance()
        if (event.phase == TickEvent.Phase.END) {
            if (!mc.options.keyUse.isDown) useLatched = false
            // Страховка: каким бы путём (колесо, цифры, другой мод) ни сменился слот, пока монитор включён,
            // слот возвращается до отправки на сервер, и хотбар остаётся «мёртвым», как у FPV-монитора.
            val inventory = mc.player?.inventory
            if (inventory != null && isMonitorActive(mc.player)) {
                if (lockedSlot < 0) lockedSlot = inventory.selected
                else if (inventory.selected != lockedSlot) inventory.selected = lockedSlot
            } else {
                lockedSlot = -1
            }
            return
        }
        // START: до обработки клавиш в Minecraft.tick - съедаем нажатия, которые сменили бы слот или открыли меню
        if (!isMonitorActive(mc.player)) return
        mc.options.keyHotbarSlots.forEach { while (it.consumeClick()) Unit }
        while (mc.options.keyDrop.consumeClick()) Unit
        while (mc.options.keySwapOffhand.consumeClick()) Unit
        while (mc.options.keyInventory.consumeClick()) Unit
    }

    @SubscribeEvent
    fun onInteractionKey(event: InputEvent.InteractionKeyMappingTriggered) {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return
        if (!isMonitorActive(player)) {
            // Нажатие, которым монитор включили: его повтор не должен сразу выключить монитор
            if (event.isUseItem && player.mainHandItem.item === ModItems.WING_DRONE_MONITOR.get()) useLatched = true
            return
        }
        event.setSwingHand(false)
        event.isCanceled = true
        if (!event.isUseItem || event.hand != InteractionHand.MAIN_HAND || useLatched) return
        useLatched = true
        // Мимо блоков и сущностей под прицелом: сразу use() монитора, который выключает управление
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    /**
     * Пока монитор включён, обычный интерфейс прячется, как у экрана FPV-монитора: хотбар, название предмета в руке
     * и ванильный прицел (свой прицел рисует WingDroneHudOverlay). Хотбар вернётся, когда монитор выключат (ПКМ).
     */
    @SubscribeEvent
    fun onRenderGuiOverlay(event: RenderGuiOverlayEvent.Pre) {
        val overlay = event.overlay
        if (overlay != VanillaGuiOverlay.HOTBAR.type()
            && overlay != VanillaGuiOverlay.ITEM_NAME.type()
            && overlay != VanillaGuiOverlay.CROSSHAIR.type()
        ) return
        if (isMonitorActive(Minecraft.getInstance().player)) event.isCanceled = true
    }

    /**
     * Пока монитор включён, игрок смотрит через камеру аппарата: его рука с монитором в кадре быть не должна
     * (как у FPV-монитора, где руку тоже не видно).
     */
    @SubscribeEvent
    fun onRenderHand(event: RenderHandEvent) {
        if (isMonitorActive(Minecraft.getInstance().player)) event.isCanceled = true
    }

    /** Колесо мыши не листает хотбар (смена слота выключила бы монитор). Зум дрона получает событие раньше. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onScroll(event: InputEvent.MouseScrollingEvent) {
        if (isMonitorActive(Minecraft.getInstance().player)) event.isCanceled = true
    }
}
