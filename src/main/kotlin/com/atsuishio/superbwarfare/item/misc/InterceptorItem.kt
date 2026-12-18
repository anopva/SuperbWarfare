package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.client.animation.InterceptorReloadPose
import com.atsuishio.superbwarfare.client.renderer.item.InterceptorItemRenderer
import com.atsuishio.superbwarfare.config.server.InterceptorConfig
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.network.message.receive.InterceptorNoticeMessage as Notice
import com.atsuishio.superbwarfare.tools.sendPacket
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.model.HumanoidModel
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.network.message.receive.InterceptorSpinMessage
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneWatchdog
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.Entity
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraftforge.client.extensions.common.IClientItemExtensions
import software.bernie.geckolib.animatable.GeoItem
import software.bernie.geckolib.constant.DataTickets
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.AnimationState
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.core.`object`.PlayState
import software.bernie.geckolib.util.GeckoLibUtil
import java.util.function.Consumer

/**
 * Пусковая с дроном-перехватчиком. удержание ЛКМ -> дрон улетает, ПКМ — прицеливание (приближение), модель меняется на пустую пусковую (она остаётся в руках).
 * Перезарядка — клавиша R (общий [com.atsuishio.superbwarfare.network.message.send.ReloadMessage]): пока не пройдёт
 * [RELOAD_TICKS] тиков, пусковая должна оставаться в основной руке; из инвентаря берётся один предмет
 * [ModItems.INTERCEPTOR_DRONE] (в творческом режиме не нужен).
 */
open class InterceptorItem : Item(Properties().stacksTo(1)), GeoItem {
    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    override fun initializeClient(consumer: Consumer<IClientItemExtensions>) {
        super.initializeClient(consumer)
        consumer.accept(object : IClientItemExtensions {
            private val renderer: BlockEntityWithoutLevelRenderer = InterceptorItemRenderer()

            override fun getCustomRenderer(): BlockEntityWithoutLevelRenderer = renderer

            private val reloadPose = InterceptorReloadPose.POSE

            // Поза рук как у пистолетов мода (см. PoseTool): целится двумя руками,
            // при спринте на земле — поза «заряженного арбалета»
            override fun getArmPose(entity: LivingEntity, hand: InteractionHand, stack: ItemStack): HumanoidModel.ArmPose =
                if (isReloading(stack)) reloadPose
                else if (isSpinningUp(stack) || (isLaunched(stack) &&
                    entity.level().gameTime - (stack.tag?.getLong(TAG_LAUNCH_TIME) ?: 0L) in 0L until FIRE_TICKS))
                    InterceptorReloadPose.BRACE
                else if (entity.isSprinting && entity.onGround()) HumanoidModel.ArmPose.CROSSBOW_CHARGE
                else HumanoidModel.ArmPose.BOW_AND_ARROW
        })
    }

    protected open fun predicate(state: AnimationState<InterceptorItem>): PlayState {
        val stack = state.getData(DataTickets.ITEMSTACK)
        if (stack != null && isReloading(stack)) {
            return state.setAndContinue(
                RawAnimation.begin().thenPlay("animation.interceptor.reload").thenLoop("animation.interceptor.idle")
            )
        }
        if (stack != null && isSpinningUp(stack)) {
            // винты раскручиваются, дрон ещё на пусковой. После раскрутки (2 c) винты держат полные обороты
            // (spinup_hold), пока сервер не отделит дрон: иначе при пинге анимация кончается раньше и винты сбрасываются в 0°
            return state.setAndContinue(
                RawAnimation.begin().thenPlay("animation.interceptor.spinup").thenLoop("animation.interceptor.spinup_hold")
            )
        }
        if (stack != null && !isLaunched(stack)) {
            // раскрутку прервали, и пусковую взяли обратно в руку: винты доворачиваются и замирают, а не встают в 0° сразу
            val down = spinDownAnimation(stack)
            if (down != null) {
                return state.setAndContinue(RawAnimation.begin().thenPlay(down).thenLoop("animation.interceptor.idle"))
            }
        }
        if (stack != null && isLaunched(stack)) {
            // fire — только сразу после выстрела, а не при каждом доставании пустой пусковой
            val sinceLaunch = InterceptorHandMotion.clientGameTime() - (stack.tag?.getLong(TAG_LAUNCH_TIME) ?: 0L)
            if (sinceLaunch >= FIRE_TICKS) {
                return state.setAndContinue(RawAnimation.begin().thenLoop("animation.interceptor.launched"))
            }
            return state.setAndContinue(
                RawAnimation.begin().thenPlay("animation.interceptor.fire").thenLoop("animation.interceptor.launched")
            )
        }
        return state.setAndContinue(
            RawAnimation.begin().thenLoop("animation.interceptor.idle")
        )
    }

    override fun registerControllers(data: AnimatableManager.ControllerRegistrar) {
        data.add(AnimationController(this, "controller", 0) { predicate(it) })
    }

    override fun getAnimatableInstanceCache(): AnimatableInstanceCache = cache

    override fun appendHoverText(stack: ItemStack, level: Level?, list: MutableList<Component>, flag: TooltipFlag) {
        super.appendHoverText(stack, level, list, flag)
        if (!isEmpty(stack)) {
            list.add(Component.translatable("tooltip.superbwarfare.interceptor.launch").withStyle(ChatFormatting.GRAY))
        }
        list.add(Component.translatable("tooltip.superbwarfare.interceptor.reload").withStyle(ChatFormatting.GRAY))
        val mode = (stack.tag?.getInt(TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
            .coerceIn(InterceptorDroneEntity.TARGET_MODE_ALL, InterceptorDroneEntity.TARGET_MODE_LAST)
        list.add(Component.translatable("tooltip.superbwarfare.interceptor.priority", targetModeName(mode)).withStyle(ChatFormatting.YELLOW))
        list.add(Component.translatable("tooltip.superbwarfare.interceptor.scroll_hint").withStyle(ChatFormatting.DARK_GRAY))
        list.add(Component.translatable("tooltip.superbwarfare.interceptor.need_drone").withStyle(ChatFormatting.DARK_GRAY))
    }

    /** Пусковая без дрона: после выстрела (метка [TAG_LAUNCHED]); у [InterceptorLauncherItem] всегда */
    protected open fun isEmpty(stack: ItemStack): Boolean = isLaunched(stack)

    /** ПКМ — прицеливание (приближение на клиенте), поэтому «использование» предмета ничего не запускает. */
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> =
        InteractionResultHolder.pass(player.getItemInHand(hand))

    /** ЛКМ ломать блоки и бить сущностей этим предметом не должна */
    override fun canAttackBlock(state: BlockState, level: Level, pos: BlockPos, player: Player): Boolean = false

    /**
     * Выстрел (ЛКМ): вызывается на клиенте (сразу начинается раскрутка)
     * и на сервере по пакету [com.atsuishio.superbwarfare.network.message.send.InterceptorFireMessage].
     * Возвращает true, если выстрел разрешён.
     */
    fun tryFire(level: Level, player: Player, stack: ItemStack, press: Int): Boolean {
        if (press <= 0 || !canOperate(player, stack)) return false
        if (isEmpty(stack) || isReloading(stack) || isSpinningUp(stack)) return false

        // Лимит одновременно летящих дронов проверяет только сервер. Клиент уже мог начать раскрутку
        // локально, поэтому при отказе сервер заново синхронизирует с клиентом только ячейку пусковой.
        if (!level.isClientSide && player is ServerPlayer) {
            val limit = InterceptorConfig.MAX_ACTIVE_PER_PLAYER.get()
            if (limit > 0 && InterceptorDroneWatchdog.atLimit(player, limit)) {
                player.sendPacket(Notice(Notice.LIMIT, limit))
                return false
            }
        }

        // Начинается раскрутка винтов; сам дрон отделится через SPINUP_TICKS (см. inventoryTick -> launchDrone)
        stack.removeTagKey(TAG_SPINDOWN_START)
        stack.removeTagKey(TAG_SPINDOWN_BUCKET)
        stack.orCreateTag.putBoolean(TAG_SPINUP, true)
        stack.orCreateTag.putLong(TAG_SPINUP_START, level.gameTime)

        if (!level.isClientSide) {
            actions[stack] = Action(player.uuid, player.inventory.selected, level.gameTime, press)
            player.sendPacketToTrackingThis(InterceptorSpinMessage(player.id))
        }
        return true
    }

    /** Через SPINUP_TICKS после начала раскрутки: дрон отделяется от пусковой (только сервер) */
    private fun launchDrone(level: Level, player: Player, stack: ItemStack) {
        // Preserve the actual release speed if the path or spawn is rejected.
        cancelSpin(stack, level)
        if (player is ServerPlayer) {
            val limit = InterceptorConfig.MAX_ACTIVE_PER_PLAYER.get()
            if (InterceptorDroneWatchdog.atLimit(player, limit)) {
                player.sendPacket(Notice(Notice.LIMIT, limit))
                return
            }
        }
        val look = player.lookAngle
        val drone = InterceptorDroneEntity(player, level)
        drone.setTargetMode(stack.tag?.getInt(TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
        val pos = player.eyePosition.add(look.scale(0.8)).add(0.0, -0.2, 0.0)
        val eye = player.eyePosition
        if (pos.y >= level.maxBuildHeight - 2.0 ||
            level.clip(ClipContext(eye, pos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type != HitResult.Type.MISS) {
            player.sendPacket(Notice(Notice.BLOCKED, 0))
            return
        }
        drone.moveTo(pos.x, pos.y, pos.z, player.yRot, player.xRot)
        drone.yRotO = drone.yRot
        drone.xRotO = drone.xRot
        drone.prepareDeparture(player.yRot, player.xRot)
        if (!drone.clearDeparture()) {
            player.sendPacket(Notice(Notice.BLOCKED, 0))
            return
        }
        if (!level.addFreshEntity(drone) || drone.isRemoved) {
            player.sendPacket(Notice(Notice.FAILED, 0))
            return
        }
        stack.removeTagKey(TAG_SPINDOWN_START)
        stack.removeTagKey(TAG_SPINDOWN_BUCKET)
        stack.orCreateTag.putBoolean(TAG_LAUNCHED, true)
        stack.orCreateTag.putInt(TAG_FLIGHT_ID, drone.id)
        stack.orCreateTag.putLong(TAG_LAUNCH_TIME, level.gameTime)
    }

    private fun canOperate(player: Player, stack: ItemStack): Boolean =
        player.mainHandItem === stack && player.isAlive && !player.isSpectator &&
            !player.hasEffect(ModMobEffects.SHOCK.get())

    // A saved or copied stack must never resume an old launch or spend ammo.
    private fun continuing(player: Player, stack: ItemStack, now: Long): Boolean {
        val action = actions[stack] ?: return false
        if (action.owner != player.uuid || action.slot != player.inventory.selected ||
            now - action.lastTick !in 0L..1L || !canOperate(player, stack)) return false
        action.lastTick = now
        return true
    }

    // A press starts the motor, never a launch by itself. A separate, ordered
    // input edge confirms a completed hold. Missing input defaults to cancel.
    fun finishHold(player: Player, stack: ItemStack, complete: Boolean, press: Int) {
        if (!isSpinningUp(stack) || (complete && player.mainHandItem !== stack)) return
        val level = player.level()
        if (!level.isClientSide) {
            val action = actions[stack] ?: return
            if (action.owner != player.uuid || action.press != press || press <= 0) return
            if (complete && action.slot == player.inventory.selected && canOperate(player, stack)) {
                action.confirmed = true
                return
            }
        }
        cancelSpin(stack, level)
    }

    private fun cancelSpin(stack: ItemStack, level: Level) {
        val elapsed = (level.gameTime - (stack.tag?.getLong(TAG_SPINUP_START) ?: level.gameTime))
            .coerceIn(0L, SPINUP_TICKS)
        stack.orCreateTag.putLong(TAG_SPINDOWN_START, level.gameTime)
        stack.orCreateTag.putInt(TAG_SPINDOWN_BUCKET, spinDownBucket(elapsed))
        stopSpinUp(stack)
        if (!level.isClientSide) actions.remove(stack)
    }

    private fun stopSpinUp(stack: ItemStack) {
        stack.removeTagKey(TAG_SPINUP)
        stack.removeTagKey(TAG_SPINUP_START)
    }

    /** Пусковая без дрона и не в перезарядке: ЛКМ запускает перезарядку (клиент проверяет это перед отправкой пакета) */
    fun canStartReload(stack: ItemStack): Boolean = isEmpty(stack) && !isReloading(stack)

    /** Selection applies to the next launch, including a currently empty launcher. */
    fun canChangeTargetMode(stack: ItemStack): Boolean = !isReloading(stack) && !isSpinningUp(stack)

    fun changeTargetMode(player: ServerPlayer, stack: ItemStack, direction: Int) {
        if (!canOperate(player, stack) || !canChangeTargetMode(stack)) return
        if (direction != 1 && direction != -1) return
        val now = player.level().gameTime
        val last = lastModeChange[player]
        if (last != null && last.tick == now && last.slot == player.inventory.selected &&
            last.direction == direction) return
        lastModeChange[player] = ModeStep(now, player.inventory.selected, direction)
        val current = (stack.tag?.getInt(TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
            .coerceIn(InterceptorDroneEntity.TARGET_MODE_ALL, InterceptorDroneEntity.TARGET_MODE_LAST)
        val count = InterceptorDroneEntity.TARGET_MODE_LAST - InterceptorDroneEntity.TARGET_MODE_ALL + 1
        val next = Math.floorMod(current - InterceptorDroneEntity.TARGET_MODE_ALL + Integer.signum(direction), count) + InterceptorDroneEntity.TARGET_MODE_ALL
        stack.orCreateTag.putInt(TAG_TARGET_MODE, next)
        player.inventory.setChanged()
        syncHotbarSlot(player, player.inventory.selected)
    }

    private fun targetModeName(mode: Int): Component =
        Component.translatable(InterceptorDroneEntity.targetModeKey(mode))

    /** Клавиша R (сервер): начать перезарядку основной руки. Вызывается из ReloadMessage. */
    fun tryReload(player: Player, stack: ItemStack) {
        if (player.level().isClientSide || !canOperate(player, stack)) return
        if (!isEmpty(stack) || isReloading(stack)) return
        if (!player.isCreative && findDrone(player) == null) {
            player.sendPacket(Notice(Notice.EMPTY, 0))
            return
        }
        val tag = stack.orCreateTag
        actions[stack] = Action(player.uuid, player.inventory.selected, player.level().gameTime)
        tag.putBoolean(TAG_RELOADING, true)
        tag.putLong(TAG_RELOAD_START, player.level().gameTime)
        tag.putInt(TAG_RELOAD_STAGE, 0)
        player.level().playSound(
            null, player,
            ModSounds.INTERCEPTOR_RELOAD_START.get(), SoundSource.PLAYERS, 1.0f, 1.0f
        )
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slot: Int, selected: Boolean) {
        super.inventoryTick(stack, level, entity, slot, selected)
        // свой ID у каждого стака, иначе все пусковые делят одно состояние анимации
        if (level is ServerLevel) GeoItem.getOrAssignId(stack, level)
        if (!level.isClientSide && isSpinningUp(stack)) {
            val shooter = entity as? Player
            val elapsed = level.gameTime - (stack.tag?.getLong(TAG_SPINUP_START) ?: level.gameTime)
            if (shooter == null || !selected || !continuing(shooter, stack, level.gameTime) ||
                elapsed !in 0L..(SPINUP_TICKS + 40L)) {
                cancelSpin(stack, level)
            } else if (elapsed >= SPINUP_TICKS && actions[stack]?.confirmed == true) {
                launchDrone(level, shooter, stack)
            }
            return
        }
        if (level.isClientSide || !isReloading(stack)) return
        val tag = stack.tag ?: return
        val player = entity as? Player

        // Убрал из руки — перезарядка отменяется
        if (player == null || !selected || !continuing(player, stack, level.gameTime)) {
            cancelReload(stack)
            player?.sendPacket(Notice(Notice.CANCEL, 0))
            return
        }

        val elapsed = level.gameTime - tag.getLong(TAG_RELOAD_START)

        // 1) дрон влетает в кадр (анимация: появляется на 0.3 с и летит к пусковой)
        if (tag.getInt(TAG_RELOAD_STAGE) < 1 && elapsed >= ARRIVE_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 1)
            level.playSound(
                null, player,
                ModSounds.INTERCEPTOR_DRONE_ARRIVE.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        // 2) дрон встал на место — лязг
        if (tag.getInt(TAG_RELOAD_STAGE) < 2 && elapsed >= CLICK_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 2)
            level.playSound(
                null, player,
                ModSounds.INTERCEPTOR_RELOAD_DOCK.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        // 3) всё встало и успокоилось — щелчок готовности
        if (tag.getInt(TAG_RELOAD_STAGE) < 3 && elapsed >= READY_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 3)
            level.playSound(
                null, player,
                ModSounds.INTERCEPTOR_RELOAD_READY.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        if (elapsed >= RELOAD_TICKS) {
            if (!player.isCreative) {
                val ammo = findDrone(player)
                if (ammo == null) {
                    // дрон успели убрать из инвентаря
                    cancelReload(stack)
                    player.sendPacket(Notice(Notice.EMPTY, 0))
                    return
                }
                ammo.shrink(1)
            }
            finishReload(player, stack)
        }
    }

    protected open fun finishReload(player: Player, stack: ItemStack) {
        cancelReload(stack)
        stack.removeTagKey(TAG_LAUNCHED)
        stack.removeTagKey(TAG_FLIGHT_ID)
        stack.removeTagKey(TAG_LAUNCH_TIME)
    }

    private fun cancelReload(stack: ItemStack) {
        actions.remove(stack)
        stack.removeTagKey(TAG_RELOADING)
        stack.removeTagKey(TAG_RELOAD_START)
        stack.removeTagKey(TAG_RELOAD_STAGE)
    }

    private fun findDrone(player: Player): ItemStack? =
        player.inventory.items.firstOrNull { !it.isEmpty && it.`is`(ModItems.INTERCEPTOR_DRONE.get()) }

    // Смена NBT (Launched) не должна запускать анимацию «доставания» предмета
    override fun shouldCauseReequipAnimation(oldStack: ItemStack, newStack: ItemStack, slotChanged: Boolean): Boolean {
        if (!slotChanged && oldStack.item is InterceptorItem && newStack.item is InterceptorItem) return false
        return slotChanged || oldStack.item != newStack.item
    }

    companion object {
        // Vanilla -2 targets a player inventory slot even in the creative menu.
        fun syncHotbarSlot(player: ServerPlayer, slot: Int) {
            if (slot !in 0..8) return
            player.connection.send(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(
                -2, 0, slot, player.inventory.getItem(slot)
            ))
        }


        private class ModeStep(val tick: Long, val slot: Int, val direction: Int)
        private val lastModeChange = java.util.WeakHashMap<Player, ModeStep>()
        private class Action(val owner: java.util.UUID, val slot: Int, var lastTick: Long,
                             val press: Int = 0, var confirmed: Boolean = false)
        private val actions = java.util.WeakHashMap<ItemStack, Action>()

        const val TAG_SPINUP = "InterceptorSpinup"
        const val TAG_SPINUP_START = "InterceptorSpinupStart"
        /** Сколько тиков винты раскручиваются до отделения дрона (2 c, как длина animation.interceptor.spinup) */
        const val SPINUP_TICKS = 40L
        const val TAG_LAUNCHED = "InterceptorLaunched"
        const val TAG_TARGET_MODE = "InterceptorTargetMode"
        const val TAG_RELOADING = "InterceptorReloading"
        const val TAG_LAUNCH_TIME = "InterceptorLaunchTime"
        const val FIRE_TICKS = 18L // 0.9 c, как длина animation.interceptor.fire
        const val TAG_FLIGHT_ID = "InterceptorFlightId"
        const val DRONE_GONE_TICKS = 4L
        const val TAG_RELOAD_START = "InterceptorReloadStart"
        const val TAG_RELOAD_STAGE = "InterceptorReloadStage" // 0 — идёт, 1 — сыгран влёт дрона, 2 — сыгран лязг посадки
        const val RELOAD_TICKS = 68L // 3.4 c, как длина animation.interceptor.reload
        const val ARRIVE_TICK = 11L // 0.55 c: рука взяла дрон из инвентаря (дрон появляется в руке)
        const val CLICK_TICK = 43L // 2.15 c: звук посадки стартует за 0.15 с до пика, пик на 2.3 c — первое прижатие
        const val READY_TICK = 64L // 3.2 c: рука отпустила и вернулась на рукоять — щелчок готовности
        /**
         * Масштаб пусковой в первом лице (display firstperson_*): 1.0 — размер модели как есть, она вдвое больше Glock,
         * 0.55 даёт корпус пусковой (рукоять + голова) по размеру как пистолет мода. Третье лицо не затрагивается.
         * Для левой руки к нему добавляется прежний множитель [FIRST_PERSON_LEFT_FACTOR]. Руки игрока рисуются
         * без этого уменьшения (см. InterceptorArmScale), иначе они стали бы тонкими.
         */
        const val FIRST_PERSON_SCALE = 0.55f
        const val FIRST_PERSON_LEFT_FACTOR = 0.7f

        /** Прерванная раскрутка: когда (игровое время) и до какого оборота дошла (см. [spinDownBucket]) */
        const val TAG_SPINDOWN_START = "InterceptorSpindownStart"
        const val TAG_SPINDOWN_BUCKET = "InterceptorSpindownBucket"
        /** Дольше самой длинной animation.interceptor.spindown_N (2.07 c) спад уже не показываем */
        const val SPINDOWN_TICKS = 42L

        /**
         * Номер анимации spindown_N (3..10, шаг 0.2 c раскрутки, 4 тика) по тому, сколько тиков успели раскручивать.
         * Раньше 10 тиков (0.5 c) винты почти стоят, и спад не нужен: возвращает 0.
         */
        fun spinDownBucket(elapsedTicks: Long): Int {
            val k = Math.round(elapsedTicks / 4.0).toInt().coerceAtMost(10)
            return if (k < 3) 0 else k
        }

        /** Имя анимации спада для этой пусковой прямо сейчас или null (только клиент, берёт игровое время клиента) */
        fun spinDownAnimation(stack: ItemStack): String? {
            val tag = stack.tag ?: return null
            val bucket = tag.getInt(TAG_SPINDOWN_BUCKET)
            if (bucket !in 3..10 || !tag.contains(TAG_SPINDOWN_START)) return null
            val since = InterceptorHandMotion.clientGameTime() - tag.getLong(TAG_SPINDOWN_START)
            if (since < 0 || since > SPINDOWN_TICKS) return null
            return "animation.interceptor.spindown_$bucket"
        }

        fun isSpinningUp(stack: ItemStack) = stack.tag?.getBoolean(TAG_SPINUP) == true

        fun isLaunched(stack: ItemStack) = stack.tag?.getBoolean(TAG_LAUNCHED) == true

        fun isReloading(stack: ItemStack) = stack.tag?.getBoolean(TAG_RELOADING) == true
    }
}
