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
import net.minecraft.world.item.Rarity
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
 * ПКМ по пусковой с установленным аппаратом подключает монитор, Shift + ПКМ отключает.
 * ПКМ в воздухе включает режим управления, но только пока двигатель работает.
 * Отключение монитора аппарат не уничтожает.
 */
class WingDroneMonitorItem : Item(Properties().stacksTo(1).rarity(Rarity.UNCOMMON)) {

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        if (level.isClientSide || hand != InteractionHand.MAIN_HAND) return InteractionResultHolder.pass(stack)

        val tag = stack.getOrCreateTag()
        if (!tag.getBoolean(LINKED)) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.not_linked").withStyle(ChatFormatting.RED),
                true
            )
            return InteractionResultHolder.fail(stack)
        }

        if (tag.getBoolean(USING)) {
            tag.putBoolean(USING, false)
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.control_off").withStyle(ChatFormatting.GRAY),
                true
            )
            return InteractionResultHolder.success(stack)
        }

        val wingDrone = findWingDrone(level, stack)
        if (wingDrone != null) {
            tag.putBoolean(USING, true)
            player.displayClientMessage(Component.translatable("tips.superbwarfare.wing_drone_monitor.control_on").withStyle(ChatFormatting.GREEN), true)
            return InteractionResultHolder.success(stack)
        }

        val launcher = findLauncher(level, stack)
        if (launcher == null) {
            // Установка не загружена или далеко: подключение сохраняется, но управлять пока нельзя
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.out_of_range")
                    .withStyle(ChatFormatting.RED), true
            )
            return InteractionResultHolder.fail(stack)
        }
        if (!launcher.isEngineRunning()) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.engine_off")
                    .withStyle(ChatFormatting.RED), true
            )
            return InteractionResultHolder.fail(stack)
        }

        tag.putBoolean(USING, true)
        player.displayClientMessage(
            Component.translatable("tips.superbwarfare.wing_drone_monitor.control_on").withStyle(ChatFormatting.GREEN),
            true
        )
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
            if (linkedWingDrone == null) {
                disLink(stack)
                return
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
            if (!launcher.hasDrone() || launcher.getController() != entity.stringUUID) {
                disLink(stack)
                return
            }
            tag.putDouble("PosX", launcher.x)
            tag.putDouble("PosY", launcher.y)
            tag.putDouble("PosZ", launcher.z)
        }

        if (tag.getBoolean(USING)) {
            // Управление действует, только пока монитор в руке, установка найдена и двигатель работает
            val engineOff = launcher == null || !launcher.isEngineRunning()
            if (!selected || engineOff) {
                tag.putBoolean(USING, false)
                if (selected && entity is Player) {
                    entity.displayClientMessage(
                        Component.translatable("tips.superbwarfare.wing_drone_monitor.engine_off")
                            .withStyle(ChatFormatting.RED), true
                    )
                }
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
        fun linkToWingDrone(stack: ItemStack, wingDrone: WingDroneEntity, player: Player) {
            val tag = stack.getOrCreateTag()
            tag.putBoolean(LINKED, true)
            tag.putBoolean(USING, false)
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
