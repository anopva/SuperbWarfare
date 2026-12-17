package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.localPlayer
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * Монитор «Wing Drone». Намеренно НЕ наследует MonitorItem и хранит состояние в своих NBT-ключах:
 * весь код FPV-дрона проверяет предмет через `=== ModItems.MONITOR`, поэтому FPV-монитор не подключается
 * к «Wing Drone», а этот монитор не подключается к FPV и не затрагивается его логикой.
 *
 * ПКМ по пусковой с установленным аппаратом подключает монитор; после старта привязка переходит на сам аппарат, как у FPV.
 * Отключается при потере связи (дальность), уничтожении аппарата или Shift+ПКМ по аппарату.
 * ПКМ в воздухе включает режим управления.
 * Отключение монитора аппарат не уничтожает.
 */
class WingDroneMonitorItem : Item(Properties().stacksTo(1)) {

    /**
     * Как у FPV-монитора, use() выполняется и на клиенте, и на сервере: флаг Using (а с ним камера и HUD) переключается
     * у игрока сразу, не дожидаясь синхронизации предмета с сервера. Сервер проверяет те же условия и, если отказал,
     * вернёт предмет в прежнее состояние при синхронизации. Сообщения показывает только сервер.
     */
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        if (hand != InteractionHand.MAIN_HAND) return InteractionResultHolder.pass(stack)
        val server = !level.isClientSide

        fun say(key: String, color: ChatFormatting) {
            if (server) player.displayClientMessage(Component.translatable(key).withStyle(color), true)
        }

        val tag = stack.getOrCreateTag()
        if (!tag.getBoolean(LINKED)) {
            say("tips.superbwarfare.wing_drone_monitor.not_linked", ChatFormatting.RED)
            return InteractionResultHolder.fail(stack)
        }

        if (tag.getBoolean(USING)) {
            tag.putBoolean(USING, false)
            return InteractionResultHolder.success(stack)
        }

        if (findWingDrone(level, stack) != null) {
            tag.putBoolean(USING, true)
            say("tips.superbwarfare.wing_drone_monitor.control_on", ChatFormatting.GREEN)
            return InteractionResultHolder.success(stack)
        }

        val launcher = findLauncher(level, stack)
        if (launcher == null || !launcher.hasDrone()) {
            // Установка не загружена, далеко или аппарат с неё снят: подключение сохраняется, но смотреть пока нельзя
            say("tips.superbwarfare.wing_drone_monitor.out_of_range", ChatFormatting.RED)
            return InteractionResultHolder.fail(stack)
        }

        tag.putBoolean(USING, true)
        say("tips.superbwarfare.wing_drone_monitor.control_on", ChatFormatting.GREEN)
        return InteractionResultHolder.success(stack)
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slot: Int, selected: Boolean) {
        super.inventoryTick(stack, level, entity, slot, selected)
        if (level.isClientSide) return
        val tag = stack.tag ?: return
        if (!tag.getBoolean(LINKED)) {
            if (tag.getBoolean(USING)) tag.putBoolean(USING, false)
            return
        }

        val linkedWingDrone = findWingDrone(level, stack)
        if (tag.contains(LINKED_WING_DRONE) && tag.getString(LINKED_WING_DRONE) != "none") {
            // Аппарат уничтожен или связь с ним потеряна (шум на экране уже показан): монитор отключается
            if (linkedWingDrone == null || linkedWingDrone.isMonitorShutdown()) {
                disLink(stack)
                return
            }
            // Монитор передали другому игроку: управление переходит к новому держателю
            if (entity is Player && linkedWingDrone.getController() != entity.stringUUID) {
                if (!linkedWingDrone.takeOverControl(entity)) {
                    disLink(stack)
                    return
                }
                tag.putBoolean(USING, false)
            }
            tag.putDouble("PosX", linkedWingDrone.x)
            tag.putDouble("PosY", linkedWingDrone.y)
            tag.putDouble("PosZ", linkedWingDrone.z)
            if (!selected && tag.getBoolean(USING)) {
                tag.putBoolean(USING, false)
                linkedWingDrone.clearInput()
            }
            return
        }

        val launcher = findLauncher(level, stack)
        if (launcher != null) {
            // Установку сняли с аппарата или подключили другой монитор: подключение недействительно
            if (!launcher.hasDrone()) {
                disLink(stack)
                return
            }
            // Монитор передали другому игроку: управление установкой переходит к новому держателю
            if (launcher.getController() != entity.stringUUID) {
                if (entity !is Player || !launcher.takeOverControl(entity)) {
                    disLink(stack)
                    return
                }
                tag.putBoolean(USING, false)
            }
            tag.putDouble("PosX", launcher.x)
            tag.putDouble("PosY", launcher.y)
            tag.putDouble("PosZ", launcher.z)
        }

        if (tag.getBoolean(USING)) {
            // Камера на пусковой работает, пока монитор в руке и на направляющей лежит аппарат (двигатель не нужен)
            if (!selected || launcher == null || !launcher.hasDrone()) {
                tag.putBoolean(USING, false)
            }
        }
    }

    override fun shouldCauseReequipAnimation(
        oldStack: ItemStack?,
        newStack: ItemStack?,
        slotChanged: Boolean
    ): Boolean = false

    @OnlyIn(Dist.CLIENT)
    override fun appendHoverText(stack: ItemStack, world: Level?, list: MutableList<Component>, flag: TooltipFlag) {
        list.add(Component.translatable("des.superbwarfare.wing_drone_monitor").withStyle(ChatFormatting.GRAY))
        val tag = stack.tag ?: return
        if (!tag.getBoolean(LINKED) || !tag.contains("PosX")) return
        val player = localPlayer ?: return
        val pos = Vec3(tag.getDouble("PosX"), tag.getDouble("PosY"), tag.getDouble("PosZ"))
        list.add(
            Component.translatable(
                "des.superbwarfare.wing_drone_monitor.distance",
                format1D(player.position().distanceTo(pos), "m")
            ).withStyle(ChatFormatting.GRAY)
        )
    }

    companion object {
        const val LINKED = "Linked"
        const val LINKED_LAUNCHER = "LinkedLauncher"
        const val LINKED_WING_DRONE = "LinkedWingDrone"
        const val USING = "Using"

        @JvmStatic
        fun findLauncher(level: Level, stack: ItemStack): WingDroneLauncherEntity? {
            val id = stack.tag?.getString(LINKED_LAUNCHER) ?: return null
            return EntityFindUtil.findEntity(level, id) as? WingDroneLauncherEntity
        }

        @JvmStatic
        fun findWingDrone(level: Level, stack: ItemStack): WingDroneEntity? {
            val id = stack.tag?.getString(LINKED_WING_DRONE) ?: return null
            return EntityFindUtil.findEntity(level, id) as? WingDroneEntity
        }

        @JvmStatic
        fun linkToWingDrone(stack: ItemStack, wingDrone: WingDroneEntity, player: Player, keepUsing: Boolean = false) {
            val tag = stack.getOrCreateTag()
            tag.putBoolean(LINKED, true)
            // При старте с направляющей монитор ничего не меняет для игрока: камера, если была включена, остаётся включённой
            tag.putBoolean(USING, keepUsing && tag.getBoolean(USING))
            tag.putString(LINKED_LAUNCHER, "none")
            tag.putString(LINKED_WING_DRONE, wingDrone.stringUUID)
            tag.putDouble("PosX", wingDrone.x)
            tag.putDouble("PosY", wingDrone.y)
            tag.putDouble("PosZ", wingDrone.z)
            wingDrone.setController(player.stringUUID)
        }

        @JvmStatic
        fun link(stack: ItemStack, launcher: WingDroneLauncherEntity) {
            val tag = stack.getOrCreateTag()
            tag.putBoolean(LINKED, true)
            tag.putBoolean(USING, false)
            tag.putString(LINKED_LAUNCHER, launcher.stringUUID)
            tag.putString(LINKED_WING_DRONE, "none")
            tag.putDouble("PosX", launcher.x)
            tag.putDouble("PosY", launcher.y)
            tag.putDouble("PosZ", launcher.z)
        }

        @JvmStatic
        fun disLink(stack: ItemStack) {
            val tag = stack.getOrCreateTag()
            tag.putBoolean(LINKED, false)
            tag.putBoolean(USING, false)
            tag.putString(LINKED_LAUNCHER, "none")
            tag.putString(LINKED_WING_DRONE, "none")
        }
    }
}
