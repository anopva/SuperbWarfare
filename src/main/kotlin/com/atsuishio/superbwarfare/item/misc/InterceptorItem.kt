package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.client.animation.InterceptorReloadPose
import com.atsuishio.superbwarfare.client.renderer.item.InterceptorItemRenderer
import com.atsuishio.superbwarfare.config.server.InterceptorConfig
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import net.minecraft.client.model.HumanoidModel
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.entity.EntityTypeTest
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
 * Пусковая с дроном-перехватчиком. ЛКМ -> дрон улетает, ПКМ — прицеливание (приближение), модель меняется на пустую пусковую (она остаётся в руках).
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

    /** Сколько дронов-перехватчиков этого игрока сейчас летает (во всех измерениях сервера) */
    private fun countActiveDrones(player: ServerPlayer): Int {
        var count = 0
        for (serverLevel in player.server.allLevels) {
            count += serverLevel.getEntities(EntityTypeTest.forClass(InterceptorDroneEntity::class.java)) {
                it.isAlive && it.owner === player
            }.size
        }
        return count
    }

    /** Пусковая без дрона: после выстрела (метка [TAG_LAUNCHED]); у [InterceptorLauncherItem] всегда */
    protected open fun isEmpty(stack: ItemStack): Boolean = isLaunched(stack)

    /** ПКМ — прицеливание (приближение на клиенте), поэтому «использование» предмета ничего не запускает. */
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> =
        InteractionResultHolder.pass(player.getItemInHand(hand))

    /** ЛКМ ломать блоки и бить сущностей этим предметом не должна */
    override fun canAttackBlock(state: BlockState, level: Level, pos: BlockPos, player: Player): Boolean = false

    /**
     * Выстрел (ЛКМ): вызывается на клиенте (метка «выстрелено» ставится сразу, чтобы модель сменилась без задержки)
     * и на сервере по пакету [com.atsuishio.superbwarfare.network.message.send.InterceptorFireMessage].
     * Возвращает true, если выстрел разрешён.
     */
    fun tryFire(level: Level, player: Player, stack: ItemStack): Boolean {
        if (isEmpty(stack) || isReloading(stack) || isSpinningUp(stack)) return false

        // Лимит одновременно летящих дронов проверяет только сервер. Клиент уже мог поставить метку «выстрелено»
        // (чтобы модель менялась сразу), поэтому при отказе сервер заново отправляет клиенту содержимое инвентаря.
        if (!level.isClientSide && player is ServerPlayer) {
            val limit = InterceptorConfig.MAX_ACTIVE_PER_PLAYER.get()
            if (limit > 0 && countActiveDrones(player) >= limit) {
                player.displayClientMessage(Component.translatable("message.superbwarfare.interceptor.limit", limit), true)
                player.containerMenu.sendAllDataToRemote()
                return false
            }
        }

        // Начинается раскрутка винтов; сам дрон отделится через SPINUP_TICKS (см. inventoryTick -> launchDrone)
        stack.orCreateTag.putBoolean(TAG_SPINUP, true)
        stack.orCreateTag.putLong(TAG_SPINUP_START, level.gameTime)

        if (!level.isClientSide) {
            // раскрутка винтов: звук длится ровно SPINUP_TICKS (2 с), как animation.interceptor.spinup.
            // Стрелку (первый аргумент) сервер звук не шлёт: у него он уже играет локально и едет за ним
            // (InterceptorSpinSoundInstance), остальные слышат его из точки нажатия.
            level.playSound(
                player, player.x, player.y, player.z,
                ModSounds.INTERCEPTOR_SPINUP.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }
        return true
    }

    /** Через SPINUP_TICKS после начала раскрутки: дрон отделяется от пусковой (только сервер) */
    private fun launchDrone(level: Level, player: Player, stack: ItemStack) {
        stopSpinUp(stack)
        stack.removeTagKey(TAG_SPINDOWN_START)
        stack.removeTagKey(TAG_SPINDOWN_BUCKET)
        stack.orCreateTag.putBoolean(TAG_LAUNCHED, true)
        stack.orCreateTag.putLong(TAG_LAUNCH_TIME, level.gameTime)

        val look = player.lookAngle
        val drone = InterceptorDroneEntity(player, level)
        drone.setTargetMode(stack.tag?.getInt(TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
        val pos = player.eyePosition.add(look.scale(0.8)).add(0.0, -0.2, 0.0)
        drone.moveTo(pos.x, pos.y, pos.z, player.yRot, player.xRot)
        drone.yRotO = drone.yRot
        drone.xRotO = drone.xRot
        drone.deltaMovement = look.scale(LAUNCH_SPEED)
        level.addFreshEntity(drone)
        // дрон отделился от пусковой: пуск. Стрелку не шлём: он играет его сам в момент отделения по локальным часам
        // (InterceptorLaunchPrediction), остальные слышат серверный звук
        level.playSound(
            player, player.x, player.y, player.z,
            ModSounds.INTERCEPTOR_LAUNCH_ENGINE.get(), SoundSource.PLAYERS, 0.8f, 1.0f
        )
    }

    /** Раскрутка прервана (убрали пусковую из руки): обрываем звук раскрутки у всех, кто его слышит */
    private fun stopSpinSound(level: Level, player: Player) {
        if (level !is ServerLevel) return
        level.server.playerList.broadcast(
            null, player.x, player.y, player.z, 64.0, level.dimension(),
            ClientboundStopSoundPacket(ModSounds.INTERCEPTOR_SPINUP.id, SoundSource.PLAYERS)
        )
    }

    private fun stopSpinUp(stack: ItemStack) {
        stack.removeTagKey(TAG_SPINUP)
        stack.removeTagKey(TAG_SPINUP_START)
    }

    /** Пусковая без дрона и не в перезарядке: ЛКМ запускает перезарядку (клиент проверяет это перед отправкой пакета) */
    fun canStartReload(stack: ItemStack): Boolean = isEmpty(stack) && !isReloading(stack)

    /** Режим цели можно менять, только пока дрон на пусковой: не выпущен и не идёт перезарядка */
    fun canChangeTargetMode(stack: ItemStack): Boolean = !isEmpty(stack) && !isReloading(stack) && !isSpinningUp(stack)

    /** Установка режима выбора цели по прокрутке колёсика мыши (вызывается серверным пакетом). */
    fun changeTargetMode(player: Player, stack: ItemStack, direction: Int) {
        if (player.level().isClientSide || direction == 0) return
        if (!canChangeTargetMode(stack)) return
        // защита от спама пакетами: не чаще раза в MODE_CHANGE_COOLDOWN тиков на игрока
        val now = player.level().gameTime
        val last = lastModeChange[player.uuid]
        if (last != null && now - last in 0 until MODE_CHANGE_COOLDOWN) return
        lastModeChange[player.uuid] = now
        val current = (stack.tag?.getInt(TAG_TARGET_MODE) ?: InterceptorDroneEntity.TARGET_MODE_ALL)
            .coerceIn(InterceptorDroneEntity.TARGET_MODE_ALL, InterceptorDroneEntity.TARGET_MODE_LAST)
        val count = InterceptorDroneEntity.TARGET_MODE_LAST - InterceptorDroneEntity.TARGET_MODE_ALL + 1
        val next = Math.floorMod(current - InterceptorDroneEntity.TARGET_MODE_ALL + Integer.signum(direction), count) + InterceptorDroneEntity.TARGET_MODE_ALL
        stack.orCreateTag.putInt(TAG_TARGET_MODE, next)
        player.displayClientMessage(Component.translatable("message.superbwarfare.interceptor.mode_changed", targetModeName(next)), true)
    }

    private fun targetModeName(mode: Int): Component =
        Component.translatable(InterceptorDroneEntity.targetModeKey(mode))

    /** Клавиша R (сервер): начать перезарядку основной руки. Вызывается из ReloadMessage. */
    fun tryReload(player: Player, stack: ItemStack) {
        if (!isEmpty(stack) || isReloading(stack)) return
        if (!player.isCreative && findDrone(player) == null) {
            player.displayClientMessage(Component.translatable("message.superbwarfare.interceptor.no_drone"), true)
            return
        }
        val tag = stack.orCreateTag
        tag.putBoolean(TAG_RELOADING, true)
        tag.putLong(TAG_RELOAD_START, player.level().gameTime)
        tag.putInt(TAG_RELOAD_STAGE, 0)
        player.level().playSound(
            null, player.x, player.y, player.z,
            ModSounds.INTERCEPTOR_RELOAD_START.get(), SoundSource.PLAYERS, 1.0f, 1.0f
        )
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slot: Int, selected: Boolean) {
        super.inventoryTick(stack, level, entity, slot, selected)
        // свой ID у каждого стака, иначе все пусковые делят одно состояние анимации
        if (level is ServerLevel) GeoItem.getOrAssignId(stack, level)
        if (!level.isClientSide && isSpinningUp(stack)) {
            val shooter = entity as? Player
            if (shooter == null || !selected) {
                // убрали из руки — раскрутка прерывается, дрон остаётся на пусковой
                // запоминаем, до каких оборотов дошли: клиент по этому покажет спад винтов (spindown_N)
                val elapsed = (level.gameTime - (stack.tag?.getLong(TAG_SPINUP_START) ?: 0L)).coerceIn(0L, SPINUP_TICKS)
                stack.orCreateTag.putLong(TAG_SPINDOWN_START, level.gameTime)
                val bucket = spinDownBucket(elapsed)
                stack.orCreateTag.putInt(TAG_SPINDOWN_BUCKET, bucket)
                stopSpinUp(stack)
                if (shooter != null) {
                    stopSpinSound(level, shooter)
                    // спад звука вместе со спадом винтов; стрелку не шлём: у него он играется локально (InterceptorSpinSoundInstance)
                    if (bucket >= 3) {
                        level.playSound(
                            shooter, shooter.x, shooter.y, shooter.z,
                            ModSounds.INTERCEPTOR_SPINDOWN[bucket - 3].get(), SoundSource.PLAYERS, 1.0f, 1.0f
                        )
                    }
                }
            } else if (level.gameTime - (stack.tag?.getLong(TAG_SPINUP_START) ?: 0L) >= SPINUP_TICKS) {
                launchDrone(level, shooter, stack)
            }
            return
        }
        if (level.isClientSide || !isReloading(stack)) return
        val tag = stack.tag ?: return
        val player = entity as? Player

        // Убрал из руки — перезарядка отменяется
        if (player == null || !selected) {
            cancelReload(stack)
            player?.displayClientMessage(Component.translatable("message.superbwarfare.interceptor.reload_cancelled"), true)
            return
        }

        val elapsed = level.gameTime - tag.getLong(TAG_RELOAD_START)

        // 1) дрон влетает в кадр (анимация: появляется на 0.3 с и летит к пусковой)
        if (tag.getInt(TAG_RELOAD_STAGE) < 1 && elapsed >= ARRIVE_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 1)
            level.playSound(
                null, player.x, player.y, player.z,
                ModSounds.INTERCEPTOR_DRONE_ARRIVE.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        // 2) дрон встал на место — лязг
        if (tag.getInt(TAG_RELOAD_STAGE) < 2 && elapsed >= CLICK_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 2)
            level.playSound(
                null, player.x, player.y, player.z,
                ModSounds.INTERCEPTOR_RELOAD_DOCK.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        // 3) всё встало и успокоилось — щелчок готовности
        if (tag.getInt(TAG_RELOAD_STAGE) < 3 && elapsed >= READY_TICK) {
            tag.putInt(TAG_RELOAD_STAGE, 3)
            level.playSound(
                null, player.x, player.y, player.z,
                ModSounds.INTERCEPTOR_RELOAD_READY.get(), SoundSource.PLAYERS, 1.0f, 1.0f
            )
        }

        if (elapsed >= RELOAD_TICKS) {
            if (!player.isCreative) {
                val ammo = findDrone(player)
                if (ammo == null) {
                    // дрон успели убрать из инвентаря
                    cancelReload(stack)
                    player.displayClientMessage(Component.translatable("message.superbwarfare.interceptor.no_drone"), true)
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
    }

    private fun cancelReload(stack: ItemStack) {
        stack.removeTagKey(TAG_RELOADING)
        stack.removeTagKey(TAG_RELOAD_START)
        stack.removeTagKey(TAG_RELOAD_STAGE)
    }

    private fun findDrone(player: Player): ItemStack? =
        player.inventory.items.firstOrNull { !it.isEmpty && it.`is`(ModItems.INTERCEPTOR_DRONE.get()) }

    // Смена NBT (Launched) не должна запускать анимацию «доставания» предмета
    override fun shouldCauseReequipAnimation(oldStack: ItemStack, newStack: ItemStack, slotChanged: Boolean): Boolean {
        return slotChanged || oldStack.item != newStack.item
    }

    companion object {
        /** Минимальный интервал между сменами режима одним игроком (тики); обращения только с серверного потока */
        const val MODE_CHANGE_COOLDOWN = 2L
        private val lastModeChange = HashMap<java.util.UUID, Long>()

        const val TAG_SPINUP = "InterceptorSpinup"
        const val TAG_SPINUP_START = "InterceptorSpinupStart"
        /** Сколько тиков винты раскручиваются до отделения дрона (2 c, как длина animation.interceptor.spinup) */
        const val SPINUP_TICKS = 40L
        const val TAG_LAUNCHED = "InterceptorLaunched"
        const val TAG_TARGET_MODE = "InterceptorTargetMode"
        const val TAG_RELOADING = "InterceptorReloading"
        const val TAG_LAUNCH_TIME = "InterceptorLaunchTime"
        const val FIRE_TICKS = 18L // 0.9 c, как длина animation.interceptor.fire
        const val DRONE_GONE_TICKS = 4L // 0.2 c: дрон в модели вылетел из кадра (конец движения в animation.interceptor.fire), кость скрывается
        const val TAG_RELOAD_START = "InterceptorReloadStart"
        const val TAG_RELOAD_STAGE = "InterceptorReloadStage" // 0 — идёт, 1 — сыгран влёт дрона, 2 — сыгран лязг посадки
        const val RELOAD_TICKS = 68L // 3.4 c, как длина animation.interceptor.reload
        const val ARRIVE_TICK = 11L // 0.55 c: рука взяла дрон из инвентаря (дрон появляется в руке)
        const val CLICK_TICK = 43L // 2.15 c: звук посадки стартует за 0.15 с до пика, пик на 2.3 c — первое прижатие
        const val READY_TICK = 64L // 3.2 c: рука отпустила и вернулась на рукоять — щелчок готовности
        /** Начальная скорость дрона при пуске (блоков за тик): дальше он разгоняется сам, см. InterceptorDroneEntity.LAUNCH_ACCELERATION и ACCELERATION */
        const val LAUNCH_SPEED = 0.5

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
            if (bucket < 3 || !tag.contains(TAG_SPINDOWN_START)) return null
            val since = InterceptorHandMotion.clientGameTime() - tag.getLong(TAG_SPINDOWN_START)
            if (since < 0 || since > SPINDOWN_TICKS) return null
            return "animation.interceptor.spindown_$bucket"
        }

        fun isSpinningUp(stack: ItemStack) = stack.tag?.getBoolean(TAG_SPINUP) == true

        fun isLaunched(stack: ItemStack) = stack.tag?.getBoolean(TAG_LAUNCHED) == true

        fun isReloading(stack: ItemStack) = stack.tag?.getBoolean(TAG_RELOADING) == true
    }
}
