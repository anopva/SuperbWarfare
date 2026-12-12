package com.atsuishio.superbwarfare.entity.misc

import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneLauncherClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.mixins.EntityIdCounterAccessor
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Entity.RemovalReason
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.MoverType
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.entity.OBBEntity
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.ChatFormatting
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraftforge.items.ItemHandlerHelper
import net.minecraftforge.network.NetworkHooks
import software.bernie.geckolib.animatable.GeoEntity
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.core.`object`.PlayState
import software.bernie.geckolib.util.GeckoLibUtil
import kotlin.math.abs

/**
 * Пусковая установка «Wing Drone» (этапы 1-5).
 *
 * Лёгкая сущность, не наследующая VehicleEntity: ставится предметом (как миномёт), стоит на земле,
 * при установке раскладывает опоры, наводится по двум осям и забирается ломом.
 *
 * Управление (как у миномёта):
 *  - Shift + ПКМ (с любым предметом в руке, кроме особых): повернуть платформу в сторону взгляда игрока;
 *  - Shift + колесо мыши, глядя на установку: изменить угол подъёма направляющей;
 *  - ПКМ предметом «Wing Drone» по развёрнутой установке: положить аппарат на направляющую;
 *  - ПКМ монитором «Wing Drone»: подключить монитор (Shift + ПКМ: отключить);
 *  - Ключа запуска нет: мощность по умолчанию 0%, двигатель заводится сам, когда оператор в мониторе добавляет мощность (Ctrl),
 *    и глохнет, когда мощность снова 0%; при 40% аппарат взлетает сам (на такой мощности он медленный);
 *  - Shift + ПКМ ломом: снять аппарат, а если его нет, забрать саму установку.
 *
 * Аппарат на направляющей хранится как состояние установки (HAS_DRONE) и рисуется её рендерером
 * на кости rail, поэтому всегда точно следует за наведением. Отдельной сущностью он станет при запуске.
 */
open class WingDroneLauncherEntity(type: EntityType<out WingDroneLauncherEntity>, level: Level) : Entity(type, level),
    GeoEntity, OBBEntity {

    // OBB для попаданий снарядов и наведения прицела: основание, рельса (с наклоном) и сошки.
    // Размеры и положение берутся из wing_drone_launcher.geo.json (пиксели / 16), см. getOBBs().
    // Основание для прицела и попаданий: вся плита 14 x 14 пикселей и столб над ней высотой 1.4 блока, как коробка миномёта
    // (0.8 x 1.4): навестись на установку и повернуть её можно по всей площади плиты.
    private val baseCollisionObb = OBB(Vector3d(), Vector3d(7.0 / 16, PAD_HALF_HEIGHT, 7.0 / 16), Quaterniond(), OBB.Part.BODY)
    private val railCollisionObb = OBB(Vector3d(), Vector3d(RAIL_HALF_W / 16, 2.2 / 16, 19.6 / 16), Quaterniond(), OBB.Part.BODY)
    private val bipodCollisionObb = OBB(Vector3d(), Vector3d(BIPOD_HALF_W / 16, 0.3, 1.5 / 16), Quaterniond(), OBB.Part.BODY)
    private val launcherCollisionObbs = mutableListOf(baseCollisionObb, railCollisionObb, bipodCollisionObb)

    // OBB самого аппарата на рельсе (по одному на каждую коробку DRONE_SOLID_BOXES): по ним клик монитором и прицел попадают
    // в крылья и фюзеляж, а не только в рельсу под ними.
    private val droneCollisionObbs: List<OBB> = List(DRONE_PART_COUNT) {
        OBB(Vector3d(), Vector3d(0.1, 0.1, 0.1), Quaterniond(), OBB.Part.BODY)
    }
    private val allObbs = ArrayList<OBB>()

    // Твёрдые части (как у миномёта, движок сам не пускает сквозь них): основание, сошки и рельса по участкам.
    private val collisionParts: List<WingDroneLauncherPart> = List(PART_COUNT + DRONE_PART_COUNT) { WingDroneLauncherPart(this) }
    private val collisionPartArray: Array<net.minecraftforge.entity.PartEntity<*>> =
        Array(collisionParts.size) { collisionParts[it] }

    init {
        // Резервируем подряд ID для установки и всех частей (как EnderDragon): иначе номера частей достанутся
        // следующим сущностям, и клики/попадания будут попадать не туда. setId ниже расставляет ID частям.
        setId(EntityIdCounterAccessor.`superbwarfare$getEntityCounter`().getAndAdd(collisionParts.size + 1) + 1)
    }

    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    // Текущие углы платформы по состоянию на конец прошлого тика (для плавной отрисовки)
    private var aimYawO = 0f
    private var aimPitchO = 0f
    private var aimYaw = 0f
    private var aimPitch = 0f
    private var anglesInitialized = false

    // Здоровье (только сервер). Хранится как «полученный урон», чтобы смена max_health в конфиге не лечила и не убивала установку.
    private var damageTaken = 0f

    /** Установка уже разрушена (повторные удары и взрыв собственного аппарата её не обрабатывают второй раз). */
    private var destroyed = false

    // Клиент: запущены ли циклические звуки приводов
    @JvmField
    var yawSoundPlaying = false

    @JvmField
    var pitchSoundPlaying = false

    // Клиент: запущен ли цикл звука двигателя
    @JvmField
    var engineSoundPlaying = false

    constructor(level: Level, yRot: Float) : this(ModEntities.WING_DRONE_LAUNCHER.get(), level) {
        this.yRot = yRot
        this.yRotO = yRot
        this.entityData.set(TARGET_YAW, yRot)
        this.entityData.set(AIM_YAW, yRot)
    }

    override fun getAnimatableInstanceCache(): AnimatableInstanceCache = cache

    override fun registerControllers(controllers: AnimatableManager.ControllerRegistrar) {
        controllers.add(AnimationController<WingDroneLauncherEntity>(this, "main", 0) { state ->
            // Пока опоры не разложены играем deploy, потом idle. Уже разложенная установка
            // (после загрузки чанка) сразу в idle, чтобы анимация не проигрывалась заново.
            state.setAndContinue(if (this.isDeployed()) IDLE else DEPLOY)
        })
        // Одноразовая анимация смыкания зацепов при установке аппарата (запускается с сервера)
        // Пока двигатель работает, установка слегка вибрирует (анимация engine_start, цикл 0,5 с)
        controllers.add(
            AnimationController<WingDroneLauncherEntity>(this, "drone", 0) { state ->
                if (this.isEngineRunning()) state.setAndContinue(ENGINE) else PlayState.STOP
            }.triggerableAnim("place_drone", PLACE_DRONE)
        )
    }

    override fun defineSynchedData() {
        this.entityData.define(DEPLOY_TICKS, 0)
        this.entityData.define(TARGET_YAW, 0f)
        this.entityData.define(TARGET_PITCH, 0f)
        this.entityData.define(AIM_YAW, 0f)
        this.entityData.define(AIM_PITCH, 0f)
        this.entityData.define(MOVING_YAW, false)
        this.entityData.define(MOVING_PITCH, false)
        this.entityData.define(HAS_DRONE, false)
        this.entityData.define(DRONE_TICKS, 0)
        this.entityData.define(ENGINE_TICKS, 0)
        this.entityData.define(RAIL_POWER, 0)
        this.entityData.define(CONTROLLER, NO_CONTROLLER)
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        if (compound.contains("DeployTicks")) this.entityData.set(DEPLOY_TICKS, compound.getInt("DeployTicks"))
        if (compound.contains("TargetYaw")) this.entityData.set(TARGET_YAW, compound.getFloat("TargetYaw"))
        if (compound.contains("TargetPitch")) this.entityData.set(TARGET_PITCH, compound.getFloat("TargetPitch"))
        if (compound.contains("AimYaw")) this.entityData.set(AIM_YAW, compound.getFloat("AimYaw"))
        if (compound.contains("AimPitch")) this.entityData.set(AIM_PITCH, compound.getFloat("AimPitch"))
        if (compound.contains("Controller")) this.entityData.set(CONTROLLER, compound.getString("Controller"))
        if (compound.contains("DamageTaken")) damageTaken = compound.getFloat("DamageTaken").coerceAtLeast(0f)
        if (compound.getBoolean("HasDrone")) {
            this.entityData.set(HAS_DRONE, true)
            // Уже установленный аппарат после загрузки лежит на месте, без анимации опускания
            this.entityData.set(DRONE_TICKS, DRONE_SETTLE_TICKS)
            // Двигатель после загрузки продолжает работать на полных оборотах, без повторной раскрутки
            if (compound.getBoolean("EngineRunning")) {
                this.entityData.set(ENGINE_TICKS, ENGINE_SPINUP_TICKS + 1)
                // Мощность восстанавливается, иначе после перезагрузки чанка двигатель работал бы на 0%
                setRailPower(if (compound.contains("RailPower")) compound.getDouble("RailPower") else RAIL_POWER_START.toDouble())
            }
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        compound.putInt("DeployTicks", this.entityData.get(DEPLOY_TICKS))
        compound.putFloat("TargetYaw", this.entityData.get(TARGET_YAW))
        compound.putFloat("TargetPitch", this.entityData.get(TARGET_PITCH))
        compound.putFloat("AimYaw", this.entityData.get(AIM_YAW))
        compound.putFloat("AimPitch", this.entityData.get(AIM_PITCH))
        compound.putBoolean("HasDrone", this.entityData.get(HAS_DRONE))
        compound.putBoolean("EngineRunning", isEngineRunning())
        compound.putDouble("RailPower", railPowerExact)
        compound.putString("Controller", this.entityData.get(CONTROLLER))
        compound.putFloat("DamageTaken", damageTaken)
    }

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> {
        return NetworkHooks.getEntitySpawningPacket(this)
    }

    override fun isPickable(): Boolean {
        return !this.isRemoved
    }

    /**
     * Твёрдость даёт не сама сущность, а её части (WingDroneLauncherPart): общая коробка установки описывает
     * наклонную рельсу слишком грубо. Каждая часть твёрдая так же, как миномёт.
     */
    override fun canBeCollidedWith(): Boolean = false

    /** Установку нельзя сдвинуть толчком: она стоит на месте, как миномёт на опорной плите. */
    override fun isPushable(): Boolean = false

    override fun canCollideWith(other: Entity): Boolean =
        !this.isRemoved && other.isPushable && other !is WingDroneLauncherPart

    override fun isMultipartEntity(): Boolean = true

    override fun getParts(): Array<net.minecraftforge.entity.PartEntity<*>> = collisionPartArray

    @Suppress("SENSELESS_COMPARISON")
    override fun setId(id: Int) {
        super.setId(id)
        // На клиенте id приходит из пакета появления; части получают следующие номера, как у дракона.
        // Проверка на null нужна, если движок вызовет setId ещё из конструктора Entity.
        if (collisionParts != null) collisionParts.forEachIndexed { i, part -> part.setId(id + i + 1) }
    }

    fun isDeployed(): Boolean = this.entityData.get(DEPLOY_TICKS) >= DEPLOY_DURATION

    /** Лежит ли «Wing Drone» на направляющей. */
    fun hasDrone(): Boolean = this.entityData.get(HAS_DRONE)

    /** Мощность двигателя на направляющей в процентах: по умолчанию 0, взлёт с [TAKEOFF_POWER]. */
    fun getRailPower(): Int = this.entityData.get(RAIL_POWER)

    /** Сервер: точное значение мощности (синхронизируется целым числом). */
    private var railPowerExact = 0.0
    private var railThrottleInput: Int = 0
    private var railInputTime = 0L

    /** Сервер: не пытаться взлететь повторно до этого игрового тика (после отказа «путь закрыт» сообщение не должно повторяться при зажатом Ctrl). */
    private var launchRetryTick = 0L

    private fun setRailPower(value: Double) {
        railPowerExact = value.coerceIn(0.0, 100.0)
        val shown = railPowerExact.toInt()
        if (shown != this.entityData.get(RAIL_POWER)) this.entityData.set(RAIL_POWER, shown)
    }

    /**
     * Ввод оператора с монитора, пока аппарат лежит на направляющей (пакет WingDroneMovementMessage):
     * бит 16 (Ctrl) добавляет мощность, бит 32 (Shift) убавляет, как в полёте.
     */
    fun acceptRailInput(player: Player, keys: Short) {
        if (!canBeControlledBy(player)) return
        railThrottleInput = keys.toInt() and (16 or 32)
        railInputTime = this.level().gameTime
    }

    /** Прогресс посадки аппарата на направляющую: 0 сразу после установки, 1 когда он лёг на место. */
    fun getDroneSettle(partialTick: Float): Float {
        // Клиент: свой равномерный счётчик (см. tickSettleClient), а не синхронизируемое значение, которое приходит
        // пакетами неравномерно и из-за этого заставляло анимацию дёргаться и откатываться назад
        if (this.level().isClientSide && clientSettleInit) {
            if (clientSettleTicks >= DRONE_SETTLE_TICKS) return 1f
            return Mth.clamp((clientSettleTicks + partialTick) / DRONE_SETTLE_TICKS, 0f, 1f)
        }
        val ticks = this.entityData.get(DRONE_TICKS)
        if (ticks >= DRONE_SETTLE_TICKS) return 1f
        return Mth.clamp((ticks + partialTick) / DRONE_SETTLE_TICKS, 0f, 1f)
    }

    /** Клиент: собственный счётчик тиков посадки аппарата, идёт ровно по одному за клиентский тик. */
    private var clientSettleTicks = 0
    private var clientSettleInit = false

    private fun tickSettleClient() {
        val server = this.entityData.get(DRONE_TICKS)
        if (!clientSettleInit) {
            // Первое появление: берём серверное значение (уже лежащий аппарат не должен садиться заново)
            clientSettleTicks = server
            clientSettleInit = true
            return
        }
        if (!hasDrone() || server + SETTLE_RESYNC_TICKS < clientSettleTicks) {
            // Аппарат снят или поставлен заново: счёт начался сначала
            clientSettleTicks = server
        } else if (server > clientSettleTicks + SETTLE_RESYNC_TICKS) {
            // Сильно отстали (догрузка чанка, лаг): догоняем
            clientSettleTicks = server - SETTLE_RESYNC_TICKS
        }
        if (hasDrone() && clientSettleTicks < DRONE_SETTLE_TICKS) clientSettleTicks++
    }

    /** Работает ли двигатель аппарата. */
    fun isEngineRunning(): Boolean = this.entityData.get(ENGINE_TICKS) > 0

    /** Сколько тиков работает двигатель (0, если выключен). Первые [ENGINE_SPINUP_TICKS] идёт раскрутка винта. */
    fun getEngineTicks(): Int = this.entityData.get(ENGINE_TICKS)

    /** Клиент: накопленный угол винта и его множитель скорости от мощности (сглаженный). */
    private var propAngle = 0f
    private var propAngleO = 0f
    private var propPowerFactor = propellerSpeedFactor(RAIL_POWER_START)

    /**
     * Угол поворота винта в градусах (с интерполяцией кадров). Раскрутка повторяет анимацию engine_start:
     * за 3 секунды винт разгоняется по кривой smootherstep до 2400 °/с (120 °/тик). Когда оператор в мониторе,
     * скорость вращения дополнительно зависит от мощности: чем она меньше, тем медленнее винт.
     */
    fun getPropellerAngle(partialTick: Float): Float {
        if (this.entityData.get(ENGINE_TICKS) <= 0) return 0f
        return Mth.rotLerp(partialTick, propAngleO, propAngle)
    }

    /** Клиент, раз в тик: интегрирует скорость винта (раскрутка x множитель мощности). */
    private fun tickPropeller() {
        if (this.entityData.get(ENGINE_TICKS) <= 0) {
            propAngle = 0f
            propAngleO = 0f
            propPowerFactor = propellerSpeedFactor(RAIL_POWER_START)
            return
        }
        propAngleO = propAngle
        // Обороты винта прямо пропорциональны мощности (чем меньше, тем медленнее); во время раскрутки растут по кривой раскрутки
        val target = propellerSpeedFactor(getRailPower().coerceAtLeast(RAIL_POWER_START))
        propPowerFactor += (target - propPowerFactor) * PROPELLER_POWER_SMOOTHING
        propAngle = (propAngle + (PROPELLER_MAX_SPEED * getEngineSpin(0f) * propPowerFactor).toFloat()) % 360f
    }

    /** Доля оборотов винта от 0 до 1 (та же кривая smootherstep, что и у угла): по ней звук нарастает вместе с винтом. */
    fun getEngineSpin(partialTick: Float): Float {
        val ticks = this.entityData.get(ENGINE_TICKS)
        if (ticks <= 0) return 0f
        val u = ((ticks + partialTick) / ENGINE_SPINUP_TICKS).coerceIn(0f, 1f)
        return u * u * u * (u * (u * 6f - 15f) + 10f)
    }

    /** UUID игрока, к чьему монитору подключена установка, или "none". */
    fun getController(): String = this.entityData.get(CONTROLLER)

    fun isLinked(): Boolean = getController() != NO_CONTROLLER

    /**
     * Может ли игрок сейчас управлять аппаратом: монитор подключён именно к нему, лежит в основной руке,
     * включён режим управления. Двигатель заводить не нужно: он запускается сам, когда оператор добавляет мощность.
     * Эту проверку использует сетевое управление полётом.
     */
    fun canBeControlledBy(player: Player): Boolean {
        if (!hasDrone() || getController() != player.stringUUID) return false
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return false
        val tag = stack.tag ?: return false
        return tag.getBoolean(WingDroneMonitorItem.USING) &&
                tag.getString(WingDroneMonitorItem.LINKED_LAUNCHER) == this.stringUUID
    }

    /** Разрывает подключение и очищает мониторы в инвентаре подключённого игрока. Аппарат не затрагивается. */
    private fun unlinkMonitor() {
        val id = getController()
        if (id == NO_CONTROLLER) return
        this.entityData.set(CONTROLLER, NO_CONTROLLER)
        val player = EntityFindUtil.findPlayer(this.level(), id) ?: return
        player.inventory.items.filter { it.item === ModItems.WING_DRONE_MONITOR.get() }.forEach {
            if (it.getOrCreateTag().getString(WingDroneMonitorItem.LINKED_LAUNCHER) == this.stringUUID) {
                WingDroneMonitorItem.disLink(it)
            }
        }
    }

    private fun interactMonitor(player: Player, stack: ItemStack): InteractionResult {
        val level = this.level()
        if (level.isClientSide) return InteractionResult.SUCCESS
        val tag = stack.getOrCreateTag()

        if (!player.isShiftKeyDown) {
            val message = when {
                !isDeployed() || !hasDrone() -> "tips.superbwarfare.wing_drone_monitor.need_drone"
                isLinked() -> "tips.superbwarfare.wing_drone_monitor.launcher_busy"
                // Монитор привязан к одному аппарату и к другому подключиться не может, пока не отключён Shift + ПКМ
                tag.getBoolean(WingDroneMonitorItem.LINKED) -> "tips.superbwarfare.monitor.already_linked"
                else -> null
            }
            // Монитор уже подключён именно к этой установке этим игроком: повторный ПКМ по ней включает/выключает
            // камеру (раньше писало «уже подключён», и камера включалась только ПКМ в воздух).
            if (isLinked() && getController() == player.stringUUID &&
                tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                tag.getString(WingDroneMonitorItem.LINKED_LAUNCHER) == this.stringUUID
            ) {
                return toggleCamera(player, tag)
            }
            if (message != null) {
                player.displayClientMessage(Component.translatable(message).withStyle(ChatFormatting.RED), true)
                return InteractionResult.CONSUME
            }
            this.entityData.set(CONTROLLER, player.stringUUID)
            WingDroneMonitorItem.link(stack, this)
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.monitor.linked").withStyle(ChatFormatting.GREEN), true
            )
        } else {
            // Монитор не отключается вручную: только при потере связи с аппаратом или его уничтожении
            return InteractionResult.PASS
        }
        level.playSound(
            null, this.x, this.y, this.z,
            SoundEvents.ARROW_HIT_PLAYER, SoundSource.PLAYERS, 0.5f, 1f
        )
        return InteractionResult.CONSUME
    }

    /** Включает или выключает камеру на аппарате, стоящем на направляющей. */
    private fun toggleCamera(player: Player, tag: net.minecraft.nbt.CompoundTag): InteractionResult {
        if (tag.getBoolean(WingDroneMonitorItem.USING)) {
            tag.putBoolean(WingDroneMonitorItem.USING, false)
        } else {
            tag.putBoolean(WingDroneMonitorItem.USING, true)
            // Мощность не сбрасывается; по умолчанию она 0%, для взлёта её нужно поднять до TAKEOFF_POWER
            railThrottleInput = 0
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_monitor.control_on").withStyle(ChatFormatting.GREEN), true
            )
        }
        return InteractionResult.CONSUME
    }

    fun isMovingYaw(): Boolean = this.entityData.get(MOVING_YAW)

    fun isMovingPitch(): Boolean = this.entityData.get(MOVING_PITCH)

    /** Текущий мировой угол поворота платформы (в градусах) с интерполяцией для отрисовки. */
    fun getAimYaw(partialTick: Float): Float = Mth.rotLerp(partialTick, aimYawO, aimYaw)

    /** Дополнительный (сверх базового наклона модели) угол подъёма направляющей с интерполяцией. */
    fun getAimPitch(partialTick: Float): Float = Mth.lerp(partialTick, aimPitchO, aimPitch)

    /**
     * Смещение угла направляющей (градусы, <= 0) во время раскладывания, только для отрисовки. Как у миномёта, установка
     * появляется с почти горизонтальной направляющей, и она поднимается до рабочего угла синхронно с раскладыванием ножек
     * (ножки в анимации deploy начинают движение в 0,15 с и ложатся к 0,8 с). После раскладывания смещение равно нулю.
     */
    fun getDeployPitchOffset(partialTick: Float): Float {
        val ticks = this.entityData.get(DEPLOY_TICKS)
        if (ticks >= DEPLOY_DURATION) return 0f
        val seconds = (ticks + partialTick) / 20f
        val t = ((seconds - DEPLOY_RISE_START) / (DEPLOY_RISE_END - DEPLOY_RISE_START)).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return -BASE_ELEVATION * (1f - smooth)
    }

    /** Полный угол возвышения направляющей относительно земли, для HUD. */
    fun getElevation(partialTick: Float): Float = BASE_ELEVATION + getAimPitch(partialTick)

    /** Целевой мировой угол платформы (сервер). */
    fun setTargetYaw(yaw: Float) {
        this.entityData.set(TARGET_YAW, Mth.wrapDegrees(yaw))
    }

    /** Изменить целевой угол подъёма на [delta] градусов с ограничением (сервер). */
    fun adjustPitch(delta: Float) {
        val pitch = (this.entityData.get(TARGET_PITCH) + delta).coerceIn(MIN_EXTRA_PITCH, MAX_EXTRA_PITCH)
        this.entityData.set(TARGET_PITCH, pitch)
    }

    /** Мировой угол подъёма направляющей с учётом раскладывания (для коллизий). */
    private fun collisionElevation(): Double =
        (getElevation(1f) + getDeployPitchOffset(0f)).toDouble()

    /**
     * Точка модели рельсы (x, y, z в пикселях геометрии rail) в мире: поворот вокруг оси (0, 5, 16) на угол подъёма,
     * затем по курсу платформы. Ось стоит на [PIVOT_BACK_PX] пикселей позади начала координат основания.
     */
    private fun railPoint(px: Double, py: Double, pz: Double, aimYaw: Double, elevation: Double): Vec3 {
        val e = Math.toRadians(elevation)
        val dy = py - PIVOT_HEIGHT_PX
        val f = PIVOT_BACK_PX - pz
        val up = dy * kotlin.math.cos(e) + f * kotlin.math.sin(e)
        val fwd = f * kotlin.math.cos(e) - dy * kotlin.math.sin(e)
        val b = Math.toRadians(this.yRot.toDouble())
        val a = Math.toRadians(aimYaw)
        val pivotX = this.x + kotlin.math.sin(b) * (PIVOT_BACK_PX / 16.0)
        val pivotZ = this.z - kotlin.math.cos(b) * (PIVOT_BACK_PX / 16.0)
        return Vec3(
            pivotX + (-kotlin.math.sin(a) * fwd + kotlin.math.cos(a) * px) / 16.0,
            this.y + (PIVOT_HEIGHT_PX + up) / 16.0,
            pivotZ + (kotlin.math.cos(a) * fwd + kotlin.math.sin(a) * px) / 16.0
        )
    }

    /** Точка модели основания (пиксели геометрии base) в мире: основание повёрнуто только по курсу сущности. */
    private fun basePoint(px: Double, py: Double, pz: Double): Vec3 {
        val b = Math.toRadians(this.yRot.toDouble())
        return Vec3(
            this.x + (kotlin.math.sin(b) * pz + kotlin.math.cos(b) * px) / 16.0,
            this.y + py / 16.0,
            this.z + (-kotlin.math.cos(b) * pz + kotlin.math.sin(b) * px) / 16.0
        )
    }

    /** Коробка, охватывающая точки; снизу доходит до земли (y сущности), сверху не ниже [MIN_SOLID_HEIGHT]. */
    private fun solidBox(points: List<Vec3>): AABB {
        var minX = Double.MAX_VALUE; var minZ = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE; var maxZ = -Double.MAX_VALUE
        for (p in points) {
            minX = minOf(minX, p.x); minZ = minOf(minZ, p.z)
            maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
        }
        return AABB(minX, this.y, minZ, maxX, maxOf(maxY, this.y + MIN_SOLID_HEIGHT), maxZ)
    }

    /** Мировые коробки твёрдых частей: [0] основание, [1] сошки, далее рельса участками от оси к носу. */
    private fun computePartBoxes(
        aim: Double = getAimYaw(1f).toDouble(),
        elev: Double = collisionElevation()
    ): List<AABB> {
        val boxes = ArrayList<AABB>(PART_COUNT)

        // Основание: плита 14 x 14 пикселей со стойками высотой 6.6
        val base = ArrayList<Vec3>(8)
        for (bx in doubleArrayOf(-7.0, 7.0)) for (bz in doubleArrayOf(7.0, 21.0)) for (by in doubleArrayOf(0.0, 6.6))
            base.add(basePoint(bx, by, bz))
        boxes.add(solidBox(base))

        // Сошки: перекладина на рельсе и разведённые ножки до земли
        val bipod = ArrayList<Vec3>(8)
        for (bx in doubleArrayOf(-BIPOD_HALF_W, BIPOD_HALF_W)) for (bz in doubleArrayOf(-13.1, -10.1))
            bipod.add(railPoint(bx, 2.4, bz, aim, elev))
        boxes.add(solidBox(bipod))

        // Рельса: от заднего торца (z = 18) до носа (z = -21.2), по участкам, вместе с килем и упорами
        val step = (RAIL_REAR_Z - RAIL_FRONT_Z) / RAIL_SEGMENTS
        for (i in 0 until RAIL_SEGMENTS) {
            val z0 = RAIL_REAR_Z - step * i
            val z1 = z0 - step
            val pts = ArrayList<Vec3>(8)
            for (bx in doubleArrayOf(-RAIL_HALF_W, RAIL_HALF_W)) for (bz in doubleArrayOf(z0, z1)) for (by in doubleArrayOf(2.4, 6.8))
                pts.add(railPoint(bx, by, bz, aim, elev))
            boxes.add(solidBox(pts))
        }
        return boxes
    }

    /**
     * Проверка при установке (сервер, до добавления в мир): основание, сошки и рельса не должны входить в блоки
     * ни в сложенном положении (рельса горизонтально), ни в рабочем (базовый угол подъёма).
     * Части касаются земли снизу, поэтому их коробки чуть сужаются, чтобы сама земля не считалась помехой.
     */
    fun isPlacementClear(): Boolean {
        val aim = this.entityData.get(AIM_YAW).toDouble()
        for (elev in doubleArrayOf(0.0, BASE_ELEVATION.toDouble())) {
            for (box in computePartBoxes(aim, elev)) {
                val probe = AABB(
                    box.minX + PLACEMENT_MARGIN, box.minY + PLACEMENT_MARGIN, box.minZ + PLACEMENT_MARGIN,
                    box.maxX - PLACEMENT_MARGIN, box.maxY, box.maxZ - PLACEMENT_MARGIN
                )
                if (this.level().getBlockCollisions(this, probe).iterator().hasNext()) return false
            }
        }
        return true
    }

    /**
     * OBB следуют настоящей геометрии: основание по курсу сущности, рельса по курсу платформы и углу подъёма
     * вокруг оси на блок позади центра, сошки под рельсой до земли. Нужны для попаданий снарядов и прицела.
     */
    override fun getOBBs(): MutableList<OBB> {
        val aim = getAimYaw(1f).toDouble()
        val elev = collisionElevation()
        val baseYawRad = Math.toRadians(-yRot.toDouble())
        val aimRad = Math.toRadians(-aim)

        val bc = basePoint(0.0, PAD_HALF_HEIGHT * 16.0, 14.0)
        baseCollisionObb.setCenter(Vector3d(bc.x, bc.y, bc.z))
        baseCollisionObb.updateRotation(Quaterniond().rotateY(baseYawRad))

        val rc = railPoint(0.0, 4.6, (RAIL_REAR_Z + RAIL_FRONT_Z) / 2.0, aim, elev)
        railCollisionObb.setCenter(Vector3d(rc.x, rc.y, rc.z))
        railCollisionObb.updateRotation(Quaterniond().rotateY(aimRad).rotateX(-Math.toRadians(elev)))

        val attach = railPoint(0.0, 1.9, -11.6, aim, elev)
        val legHalf = ((attach.y - this.y) / 2.0).coerceAtLeast(0.05)
        bipodCollisionObb.setCenter(Vector3d(attach.x, this.y + legHalf, attach.z))
        bipodCollisionObb.setExtents(Vector3d(BIPOD_HALF_W / 16, legHalf, 1.5 / 16))
        bipodCollisionObb.updateRotation(Quaterniond().rotateY(aimRad))

        allObbs.clear()
        allObbs.addAll(launcherCollisionObbs)
        if (hasDrone() && this.entityData.get(DRONE_TICKS) >= DRONE_SETTLE_TICKS) {
            // Те же коробки, что у твёрдых частей аппарата, но в системе рельсы: они наклоняются вместе с ней
            val rot = Quaterniond().rotateY(aimRad).rotateX(-Math.toRadians(elev))
            var n = 0
            for (b in DRONE_SOLID_BOXES) {
                val mirrors = if (b[0] <= 0.0 && b[1] >= 0.0) doubleArrayOf(1.0) else doubleArrayOf(1.0, -1.0)
                for (m in mirrors) {
                    val xa = b[0] * m
                    val xb = b[1] * m
                    // Центр и полуразмеры в пикселях рельсы; тонкое крыло утолщаем, чтобы в него было легко попасть
                    val cx = DRONE_SCALE * (xa + xb) / 2.0
                    val cy = PIVOT_HEIGHT_PX + DRONE_REL_Y + DRONE_SCALE * (b[2] + b[3]) / 2.0
                    val cz = PIVOT_BACK_PX - DRONE_REL_F + DRONE_SCALE * (b[4] + b[5]) / 2.0
                    val hx = DRONE_SCALE * kotlin.math.abs(xb - xa) / 2.0
                    val hy = maxOf(DRONE_SCALE * (b[3] - b[2]) / 2.0, DRONE_OBB_MIN_HALF_HEIGHT_PX)
                    val hz = DRONE_SCALE * (b[5] - b[4]) / 2.0
                    val c = railPoint(cx, cy, cz, aim, elev)
                    val obb = droneCollisionObbs[n++]
                    obb.setCenter(Vector3d(c.x, c.y, c.z))
                    obb.setExtents(Vector3d(hx / 16, hy / 16, hz / 16))
                    obb.updateRotation(rot)
                    allObbs.add(obb)
                }
            }
        }
        return allObbs
    }

    /** Стоит ли аппарат на рельсе окончательно: только тогда он твёрдый (во время посадки он ещё «растёт» и опускается). */
    private fun dronePartsActive(): Boolean =
        hasDrone() && this.entityData.get(DRONE_TICKS) >= DRONE_SETTLE_TICKS

    /**
     * Мировые коробки твёрдых частей самого аппарата на рельсе (крылья, фюзеляж, шайбы): из таблицы [DRONE_SOLID_BOXES]
     * в пикселях модели аппарата (масштаб 0.6 вокруг y = 12, положение на рельсе как в рендерере), зеркально по обеим сторонам.
     * Каждая коробка охватывает 8 точек в системе рельсы, поэтому следует за поворотом платформы и подъёмом направляющей.
     */
    private fun computeDroneBoxes(
        aim: Double = getAimYaw(1f).toDouble(),
        elev: Double = collisionElevation()
    ): List<AABB> {
        val boxes = ArrayList<AABB>(DRONE_PART_COUNT)
        for (b in DRONE_SOLID_BOXES) {
            val mirrors = if (b[0] <= 0.0 && b[1] >= 0.0) doubleArrayOf(1.0) else doubleArrayOf(1.0, -1.0)
            for (m in mirrors) {
                val xa = b[0] * m
                val xb = b[1] * m
                val pts = ArrayList<Vec3>(8)
                for (mx in doubleArrayOf(xa, xb)) for (my in doubleArrayOf(b[2], b[3])) for (mz in doubleArrayOf(b[4], b[5])) {
                    // Точка модели аппарата -> система рельсы (см. DRONE_REL_F / DRONE_REL_Y: z рельсы = 16 - REL_F + 0.6 z, y = 5 + REL_Y + 0.6 y)
                    pts.add(railPoint(DRONE_SCALE * mx, PIVOT_HEIGHT_PX + DRONE_REL_Y + DRONE_SCALE * my,
                        PIVOT_BACK_PX - DRONE_REL_F + DRONE_SCALE * mz, aim, elev))
                }
                boxes.add(solidBox(pts))
            }
        }
        return boxes
    }

    /** Расставить твёрдые части по модели; общая коробка сущности охватывает их все и не уходит ниже земли. */
    private fun refreshLauncherCollisionBox() {
        val boxes = computePartBoxes()
        var union = boxes[0]
        for (i in boxes.indices) {
            collisionParts[i].setBox(boxes[i])
            union = union.minmax(boxes[i])
        }
        // Аппарат на рельсе твёрдый так же, как установка: крылья и корпус не пропускают сквозь себя
        val droneBoxes = if (dronePartsActive()) computeDroneBoxes() else emptyList()
        for (i in 0 until DRONE_PART_COUNT) {
            val part = collisionParts[PART_COUNT + i]
            if (i < droneBoxes.size) {
                part.setBox(droneBoxes[i])
                union = union.minmax(droneBoxes[i])
            } else {
                part.clear()
            }
        }
        this.boundingBox = union
    }

    /**
     * Если на аппарат (его крылья или корпус на рельсе) наступить сверху, он взрывается (сервер).
     * «Наступил» значит: живое существо стоит на земле, ноги ровно на верхней грани части аппарата и перекрывает её по горизонтали.
     */
    private fun tickStepOnDrone() {
        if (!dronePartsActive()) return
        val tops = (0 until DRONE_PART_COUNT).map { collisionParts[PART_COUNT + it] }.filter { it.isPlaced }
        if (tops.isEmpty()) return
        var area = tops[0].boundingBox
        for (part in tops) area = area.minmax(part.boundingBox)
        val candidates = this.level().getEntitiesOfClass(
            net.minecraft.world.entity.LivingEntity::class.java, area.inflate(0.1, 0.4, 0.1)
        ) { it.isAlive && !it.isSpectator && it.onGround() }
        for (entity in candidates) {
            val feet = entity.boundingBox
            val onTop = tops.any {
                val pb = it.boundingBox
                kotlin.math.abs(feet.minY - pb.maxY) <= STEP_ON_TOLERANCE &&
                    feet.maxX > pb.minX && feet.minX < pb.maxX && feet.maxZ > pb.minZ && feet.minZ < pb.maxZ
            }
            if (onTop) {
                explodeDroneOnRail()
                return
            }
        }
    }

    /** Аппарат на рельсе взрывается на месте (сервер): тот же взрыв и звук, что у сбитого аппарата; установка остаётся без аппарата. */
    private fun explodeDroneOnRail() {
        if (!hasDrone()) return
        val pos = railStartPosition(getAimYaw(1f), getElevation(1f))
        // Виновник взрыва (оператор) определяется до отвязки монитора, иначе он уже будет потерян
        val attacker = if (isLinked()) com.atsuishio.superbwarfare.tools.EntityFindUtil.findPlayer(this.level(), getController()) else null
        if (isEngineRunning()) stopEngine(false)
        unlinkMonitor()
        this.entityData.set(CONTROLLER, NO_CONTROLLER)
        setRailPower(0.0)
        this.entityData.set(HAS_DRONE, false)
        this.entityData.set(DRONE_TICKS, 0)
        refreshLauncherCollisionBox()
        WingDroneEntity.detonate(this.level(), this, pos.x, pos.y, pos.z, attacker)
    }

    /**
     * Защита от проваливания: если основание оказалось в блоке (старая установка уже утонула, или её сдвинуло),
     * поднимаем её на верх этого блока. Работает только вверх и не больше чем на блок.
     */
    private fun liftOutOfGround() {
        val corners = ArrayList<Vec3>(4)
        for (bx in doubleArrayOf(-6.0, 6.0)) for (bz in doubleArrayOf(8.0, 20.0)) corners.add(basePoint(bx, 0.0, bz))
        val foot = AABB(
            corners.minOf { it.x }, this.y + 1.0E-3, corners.minOf { it.z },
            corners.maxOf { it.x }, this.y + 0.9, corners.maxOf { it.z }
        )
        var top = this.y
        for (shape in this.level().getBlockCollisions(this, foot)) {
            for (box in shape.toAabbs()) {
                if (box.intersects(foot)) top = maxOf(top, box.maxY)
            }
        }
        if (top > this.y + 1.0E-4 && top - this.y <= 1.0) {
            this.setPos(this.x, top, this.z)
            this.deltaMovement = Vec3(this.deltaMovement.x, 0.0, this.deltaMovement.z)
        }
    }

    /**
     * Движок не выталкивает того, кто уже оказался внутри твёрдой коробки (например, рельсу развернули на игрока).
     * Такого игрока или моба аккуратно выдавливаем из части по кратчайшему направлению, вниз никогда.
     * Игроков на обеих сторонах (иначе клиент тянет обратно), остальных только на сервере.
     */
    private fun pushOutOverlappingEntities() {
        val candidates = level().getEntities(
            EntityTypeTest.forClass(Entity::class.java), boundingBox.inflate(0.1)
        ) { other ->
            other !== this && other !is WingDroneLauncherPart && other !is WingDroneEntity && other.isAlive &&
                !other.noPhysics && other.vehicle == null && other !is Projectile
        }
        for (other in candidates) {
            if (other is Player && other.isSpectator) continue
            if (level().isClientSide && other !is Player) continue
            repeat(3) {
                val box = other.boundingBox
                val part = collisionParts.firstOrNull { it.isPlaced && it.boundingBox.intersects(box) } ?: return@repeat
                // На рельсу и основание можно встать, а на аппарат нельзя (взрыв): из его частей только выталкиваем в сторону
                val droneSolid = collisionParts.indexOf(part) >= PART_COUNT
                val pb = part.boundingBox
                val px = pb.maxX - box.minX   // вытолкнуть в +X
                val nx = box.maxX - pb.minX   // в -X
                val pz = pb.maxZ - box.minZ
                val nz = box.maxZ - pb.minZ
                val up = pb.maxY - box.minY
                val horizontal = minOf(px, nx, pz, nz)
                val eps = 0.01
                if (!droneSolid && up <= horizontal && up <= 0.6) {
                    other.setPos(other.x, other.y + up + eps, other.z)
                    val v = other.deltaMovement
                    if (v.y < 0.0) other.deltaMovement = Vec3(v.x, 0.0, v.z)
                    other.setOnGround(true)
                    other.fallDistance = 0f
                } else {
                    var dx = 0.0
                    var dz = 0.0
                    when (horizontal) {
                        px -> dx = px + eps
                        nx -> dx = -(nx + eps)
                        pz -> dz = pz + eps
                        else -> dz = -(nz + eps)
                    }
                    other.setPos(other.x + dx, other.y, other.z + dz)
                    // Убираем скорость, направленную обратно в установку
                    val v = other.deltaMovement
                    other.deltaMovement = Vec3(
                        if (dx != 0.0 && v.x * dx < 0.0) 0.0 else v.x,
                        v.y,
                        if (dz != 0.0 && v.z * dz < 0.0) 0.0 else v.z
                    )
                }
            }
        }
    }

    override fun tick() {
        refreshLauncherCollisionBox()
        super.tick()

        // Простая физика: падает на землю и не скользит
        if (!this.isNoGravity) {
            this.deltaMovement = this.deltaMovement.add(0.0, -0.04, 0.0)
        }
        // Движение считаем по обычному AABB сущности. AABB из OBB (union) стоит ниже позиции (нижняя грань примерно на 0.52 ниже y),
        // и move() с ним утапливал установку в землю: из-за этого старт рельсы оказывался в блоках и путь всегда был «перекрыт».
        // OBB-коробку возвращаем сразу после движения.
        this.boundingBox = this.getDimensions(this.pose).makeBoundingBox(this.x, this.y, this.z)
        this.move(MoverType.SELF, this.deltaMovement)
        if (!this.level().isClientSide) liftOutOfGround()
        refreshLauncherCollisionBox()
        val friction = if (this.onGround()) 0.6 else 0.98
        this.deltaMovement = this.deltaMovement.multiply(friction, 0.98, friction)

        if (!this.anglesInitialized) {
            this.aimYaw = this.entityData.get(AIM_YAW)
            this.aimPitch = this.entityData.get(AIM_PITCH)
            this.aimYawO = this.aimYaw
            this.aimPitchO = this.aimPitch
            this.anglesInitialized = true
        }
        this.aimYawO = this.aimYaw
        this.aimPitchO = this.aimPitch

        val level = this.level()
        if (!level.isClientSide) {
            tickDeploy()
            if (isDeployed()) tickAim()
            tickDrone()
            tickStepOnDrone()
        } else {
            tickSettleClient()
            WingDroneLauncherClient.tickDriveSounds(this)
            tickPropeller()
            tickExhaust()
        }

        this.aimYaw = this.entityData.get(AIM_YAW)
        this.aimPitch = this.entityData.get(AIM_PITCH)
        refreshLauncherCollisionBox()
        pushOutOverlappingEntities()
    }

    /** Положение трубы относительно пусковой, снятое с реальной отрисовки (только клиент), и тик снимка. */
    private var renderedExhaustOffset: Vec3? = null
    private var renderedExhaustBack: Vec3? = null
    private var renderedExhaustTick = Int.MIN_VALUE

    /** Вызывается рендерером: где в мире (относительно пусковой) нарисована труба и куда она смотрит. */
    fun setRenderedExhaust(offset: Vec3, back: Vec3) {
        renderedExhaustOffset = offset
        renderedExhaustBack = back
        renderedExhaustTick = tickCount
    }

    /**
     * Дым из трубы аппарата на направляющей (только клиент). Пока двигатель запускается и ещё некоторое время после
     * раскрутки дыма больше, потом он затихает до обычного, как в полёте.
     */
    /** Тик, в котором дым уже создан при отрисовке (чтобы не дублировать его в tick()). */
    private var emittedExhaustTick = Int.MIN_VALUE

    /** Дым прямо в момент отрисовки, в той точке, где в этом кадре нарисован срез трубы. Раз в тик. */
    fun emitExhaustFromRender(partialTick: Float) {
        if (emittedExhaustTick == tickCount) return
        if (!hasDrone() || !isEngineRunning() || getDroneSettle(1f) < 1f) return
        val offset = renderedExhaustOffset ?: return
        val back = renderedExhaustBack ?: return
        emittedExhaustTick = tickCount
        val pos = Vec3(
            Mth.lerp(partialTick.toDouble(), xOld, x),
            Mth.lerp(partialTick.toDouble(), yOld, y),
            Mth.lerp(partialTick.toDouble(), zOld, z)
        )
        val strong = getEngineTicks() <= ENGINE_SPINUP_TICKS + EXHAUST_STRONG_EXTRA_TICKS
        WingDroneExhaustClient.emit(this.level(), pos.add(offset), back, Vec3.ZERO, strong, tickCount)
    }

    private fun tickExhaust() {
        if (!hasDrone() || !isEngineRunning() || getDroneSettle(1f) < 1f) return
        // Если установка рисуется, дым создаёт рендерер в точке трубы текущего кадра
        if (tickCount - emittedExhaustTick <= 2) return
        val muzzle: Vec3
        val back: Vec3
        val rendered = renderedExhaustOffset
        if (rendered != null && tickCount - renderedExhaustTick <= WingDroneExhaustClient.RENDERED_MAX_AGE) {
            // Труба там, где аппарат реально нарисован на рельсе
            muzzle = position().add(rendered)
            back = renderedExhaustBack!!
        } else {
            val yaw = getAimYaw(1f)
            val elevation = getElevation(1f)
            // Оси корпуса на рельсе: вперёд вдоль направляющей, вверх перпендикулярно ей
            val forward = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation, yaw)
            val up = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation - 90f, yaw)
            muzzle = railStartPosition(yaw, elevation)
                .subtract(forward.scale(WingDroneExhaustClient.BACK))
                .add(up.scale(WingDroneExhaustClient.UP_RAIL))
            back = forward.scale(-1.0)
        }
        val strong = getEngineTicks() <= ENGINE_SPINUP_TICKS + EXHAUST_STRONG_EXTRA_TICKS
        WingDroneExhaustClient.emit(this.level(), muzzle, back, Vec3.ZERO, strong, tickCount)
    }

    private fun tickDrone() {
        if (!hasDrone()) {
            // Аппарата нет, двигатель работать не может
            if (isEngineRunning()) stopEngine(false)
            setRailPower(0.0)
            return
        }
        val ticks = this.entityData.get(DRONE_TICKS)
        if (ticks < DRONE_SETTLE_TICKS) this.entityData.set(DRONE_TICKS, ticks + 1)

        val engine = this.entityData.get(ENGINE_TICKS)
        if (engine > 0 && engine < ENGINE_TICKS_CAP) this.entityData.set(ENGINE_TICKS, engine + 1)

        tickRailPower()
    }

    /**
     * Мощность аппарата на направляющей. По умолчанию 0%: ключа запуска нет. Пока оператор в мониторе, Ctrl добавляет мощность,
     * Shift убавляет. Как только мощность стала больше нуля, двигатель заводится сам (3 с раскрутки винта), на 0% он глохнет.
     * Достигнув [TAKEOFF_POWER] (после раскрутки), аппарат начинает разбег по направляющей и взлетает с этой мощностью:
     * чем она ниже, тем он медленнее. Выход из монитора мощность не меняет. Без монитора аппарат взлететь не может.
     */
    private fun tickRailPower() {
        val level = this.level()
        if (!hasDrone()) {
            railThrottleInput = 0
            setRailPower(0.0)
            return
        }
        val controller = EntityFindUtil.findPlayer(level, getController())
        val active = controller != null && canBeControlledBy(controller)
        if (!active) {
            // Оператор не в мониторе: мощность остаётся как есть, ввод не принимается
            railThrottleInput = 0
            return
        }
        if (level.gameTime - railInputTime > 5L) railThrottleInput = 0
        val up = (railThrottleInput and 16) != 0
        val down = (railThrottleInput and 32) != 0
        if (up != down) setRailPower(railPowerExact + if (up) RAIL_POWER_STEP else -RAIL_POWER_STEP)

        // Двигатель заводится сам, когда есть мощность, и глохнет на нуле
        if (railPowerExact > 0.0 && !isEngineRunning()) startEngine()
        else if (railPowerExact <= 0.0 && isEngineRunning()) stopEngine(true)

        if (railPowerExact >= TAKEOFF_POWER && getEngineTicks() >= ENGINE_SPINUP_TICKS && getDroneSettle(1f) >= 1f &&
            level.gameTime >= launchRetryTick
        ) {
            launchWingDrone(controller!!)
            // Если взлёт не состоялся (путь закрыт), мощность падает ниже порога и следующая попытка не раньше чем через 2 с
            if (hasDrone()) {
                setRailPower(TAKEOFF_POWER - 1.0)
                launchRetryTick = level.gameTime + 40L
            }
        }
    }

    private fun startEngine() {
        // Звук запуска играет клиент (WingDroneLauncherClient): он привязан к пусковой, нарастает вместе с винтом
        // и не зависит от того, дошёл ли до игрока серверный звуковой пакет.
        this.entityData.set(ENGINE_TICKS, 1)
    }


    /**
     * Отделяет аппарат от направляющей и создаёт отдельную летающую сущность.
     * Вызывается автоматически, когда мощность дошла до [TAKEOFF_POWER] (см. tickRailPower).
     */
    private fun launchWingDrone(player: Player) {
        if (!hasDrone() || !isEngineRunning()) return
        if (getEngineTicks() < ENGINE_SPINUP_TICKS) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_launcher.engine_spooling")
                    .withStyle(ChatFormatting.YELLOW), true
            )
            return
        }
        if (getRailPower() < TAKEOFF_POWER) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_launcher.need_power", TAKEOFF_POWER)
                    .withStyle(ChatFormatting.YELLOW), true
            )
            return
        }

        val level = this.level()
        val yaw = getAimYaw(1f)
        val elevation = getElevation(1f)
        val direction = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation, yaw).normalize()
        // Аппарат появляется ровно там, где его рисует рендерер на направляющей, и дальше разгоняется по рельсе
        val startPos = railStartPosition(yaw, elevation)
        if (!isLaunchPathClear(startPos, direction, WingDroneEntity.runDistance(getRailPower()))) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_launcher.launch_blocked")
                    .withStyle(ChatFormatting.RED), true
            )
            return
        }
        val wingDrone = ModEntities.WING_DRONE.get().create(level) ?: return
        wingDrone.moveTo(startPos.x, startPos.y, startPos.z, yaw, -elevation)
        wingDrone.setLaunchPosition(position())
        wingDrone.prepareForLaunch(yaw, elevation, getRailPower())
        if (!level.addFreshEntity(wingDrone)) return

        this.entityData.set(HAS_DRONE, false)
        this.entityData.set(DRONE_TICKS, 0)
        val controllerId = getController()
        val controller = EntityFindUtil.findPlayer(level, controllerId)
        if (controller != null) {
            (controller.inventory.items + controller.inventory.offhand).filter { it.item === ModItems.WING_DRONE_MONITOR.get() }.forEach { stack ->
                if (stack.getOrCreateTag().getString(WingDroneMonitorItem.LINKED_LAUNCHER) == this.stringUUID) {
                    WingDroneMonitorItem.linkToWingDrone(stack, wingDrone, controller, keepUsing = true)
                }
            }
        }
        this.entityData.set(CONTROLLER, NO_CONTROLLER)
        setRailPower(0.0)
        stopEngine(false)
        level.playSound(null, x, y, z, ModSounds.WING_DRONE_LAUNCHER_LAUNCH.get(), SoundSource.NEUTRAL, 1.4f, 1f)
    }

    /**
     * Где в мире стоит «Wing Drone» на направляющей (начало разгона). Повторяет геометрию рендерера:
     * платформа вращается вокруг точки (0, 5, 16) модели (16 пикселей позади начала координат сущности),
     * направляющая поднимается вокруг той же точки, а центр аппарата лежит на рельсе
     * на [DRONE_REL_F] пикселей впереди оси и на [DRONE_REL_Y] пикселей выше неё.
     */
    fun railStartPosition(aimYaw: Float, elevation: Float): net.minecraft.world.phys.Vec3 {
        val rad = Math.toRadians(elevation.toDouble())
        val sin = kotlin.math.sin(rad)
        val cos = kotlin.math.cos(rad)
        val upPx = DRONE_REL_Y * cos + DRONE_REL_F * sin
        val forwardPx = DRONE_REL_F * cos - DRONE_REL_Y * sin

        val baseYaw = Math.toRadians(this.yRot.toDouble())
        val aim = Math.toRadians(aimYaw.toDouble())
        // Ось платформы: 1 блок позади начала координат относительно основания
        val pivotX = this.x + kotlin.math.sin(baseYaw) * (PIVOT_BACK_PX / 16.0)
        val pivotZ = this.z - kotlin.math.cos(baseYaw) * (PIVOT_BACK_PX / 16.0)
        val pivotY = this.y + PIVOT_HEIGHT_PX / 16.0
        return net.minecraft.world.phys.Vec3(
            pivotX - kotlin.math.sin(aim) * (forwardPx / 16.0),
            pivotY + upPx / 16.0,
            pivotZ + kotlin.math.cos(aim) * (forwardPx / 16.0)
        )
    }

    /** Свободен ли путь (сама установка не мешает, иначе её твёрдый корпус блокировал бы собственный запуск): вдоль рельсы и ещё [LAUNCH_CLEARANCE] блоков после неё нет препятствий для корпуса аппарата. */
    private fun isLaunchPathClear(start: net.minecraft.world.phys.Vec3, direction: net.minecraft.world.phys.Vec3, runDistance: Double): Boolean {
        val dims = ModEntities.WING_DRONE.get().dimensions
        val steps = kotlin.math.ceil(runDistance + LAUNCH_CLEARANCE).toInt()
        for (i in 0..steps) {
            val p = start.add(direction.scale(i.toDouble()))
            if (!WingDroneEntity.isVolumeFree(this.level(), this, dims.makeBoundingBox(p.x, p.y, p.z))) return false
        }
        return true
    }

    private fun stopEngine(playSound: Boolean) {
        this.entityData.set(ENGINE_TICKS, 0)
        if (playSound) {
            this.level().playSound(
                null, this.x, this.y, this.z,
                ModSounds.WING_DRONE_ENGINE_STOP.get(), SoundSource.NEUTRAL, 2f, 1f
            )
        }
    }

    private fun installDrone(player: Player, stack: ItemStack) {
        val level = this.level()
        if (!player.abilities.instabuild) stack.shrink(1)
        this.entityData.set(DRONE_TICKS, 0)
        this.entityData.set(HAS_DRONE, true)
        this.triggerAnim("drone", "place_drone")
    }

    private fun removeDrone(player: Player) {
        val level = this.level()
        if (isEngineRunning()) stopEngine(true)
        unlinkMonitor()
        this.entityData.set(HAS_DRONE, false)
        this.entityData.set(DRONE_TICKS, 0)
        level.playSound(
            null, this.x, this.y, this.z,
            ModSounds.WING_DRONE_LAUNCHER_RELEASE.get(), SoundSource.NEUTRAL, 1f, 1f
        )
        ItemHandlerHelper.giveItemToPlayer(player, ItemStack(ModItems.WING_DRONE.get()))
    }

    /** Если установку уничтожили или убрали командой, аппарат не пропадает, а выпадает предметом. */
    override fun remove(reason: RemovalReason) {
        if (!this.level().isClientSide && reason.shouldDestroy()) unlinkMonitor()
        if (!this.level().isClientSide && reason.shouldDestroy() && hasDrone()) {
            this.entityData.set(HAS_DRONE, false)
            this.spawnAtLocation(ItemStack(ModItems.WING_DRONE.get()))
        }
        super.remove(reason)
    }

    private fun tickDeploy() {
        val ticks = this.entityData.get(DEPLOY_TICKS)
        if (ticks >= DEPLOY_DURATION) return
        this.entityData.set(DEPLOY_TICKS, ticks + 1)
    }

    /** Плавно приближает текущие углы к целевым; флаги движения нужны клиенту для звука приводов. */
    private fun tickAim() {
        // Поворот платформы
        var yaw = this.entityData.get(AIM_YAW)
        val diffYaw = Mth.wrapDegrees(this.entityData.get(TARGET_YAW) - yaw)
        val movingYaw = abs(diffYaw) > ANGLE_EPSILON
        yaw = if (movingYaw) {
            yaw + (AIM_APPROACH * diffYaw).coerceIn(-MAX_YAW_SPEED, MAX_YAW_SPEED)
        } else {
            yaw + diffYaw
        }
        if (yaw != this.entityData.get(AIM_YAW)) this.entityData.set(AIM_YAW, Mth.wrapDegrees(yaw))
        if (movingYaw != isMovingYaw()) this.entityData.set(MOVING_YAW, movingYaw)

        // Подъём направляющей
        var pitch = this.entityData.get(AIM_PITCH)
        val diffPitch = this.entityData.get(TARGET_PITCH) - pitch
        val movingPitch = abs(diffPitch) > ANGLE_EPSILON
        pitch = if (movingPitch) {
            pitch + (AIM_APPROACH * diffPitch).coerceIn(-MAX_PITCH_SPEED, MAX_PITCH_SPEED)
        } else {
            pitch + diffPitch
        }
        if (pitch != this.entityData.get(AIM_PITCH)) this.entityData.set(AIM_PITCH, pitch)
        if (movingPitch != isMovingPitch()) this.entityData.set(MOVING_PITCH, movingPitch)

    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        val level = this.level()
        val stack = player.getItemInHand(hand)

        // Монитор «Wing Drone»: подключение и отключение (только основная рука)
        if (stack.`is`(ModItems.WING_DRONE_MONITOR.get())) {
            if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS
            return interactMonitor(player, stack)
        }

        // Установка аппарата: работает и с Shift, и без него
        if (stack.`is`(ModItems.WING_DRONE.get())) {
            if (!isDeployed() || hasDrone()) return InteractionResult.PASS
            if (!level.isClientSide) installDrone(player, stack)
            return InteractionResult.sidedSuccess(level.isClientSide)
        }

        if (!player.isShiftKeyDown) return InteractionResult.PASS

        if (stack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            // Сначала снимаем аппарат, и только потом забираем саму установку
            if (hasDrone()) {
                if (!level.isClientSide) removeDrone(player)
                return InteractionResult.sidedSuccess(level.isClientSide)
            }
            if (!level.isClientSide) {
                level.playSound(
                    null, this.x, this.y, this.z,
                    ModSounds.WING_DRONE_LAUNCHER_FOLD.get(), SoundSource.NEUTRAL, 1f, 1f
                )
                ItemHandlerHelper.giveItemToPlayer(player, ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get()))
                this.discard()
            }
            return InteractionResult.sidedSuccess(level.isClientSide)
        }

        // Как у миномёта: Shift + ПКМ с любым предметом в руке поворачивает платформу по взгляду
        if (isDeployed()) {
            if (!level.isClientSide) {
                setTargetYaw(player.yRot)
            }
            return InteractionResult.sidedSuccess(level.isClientSide)
        }
        return InteractionResult.PASS
    }

    /** Максимальное и текущее здоровье (текущее считает сервер; Jade получает его серверными данными). */
    fun getMaxHealth(): Float = WingDroneConfig.LAUNCHER_MAX_HEALTH.get().toFloat()

    fun getHealth(): Float = (getMaxHealth() - damageTaken).coerceAtLeast(0f)

    /**
     * Удар (ЛКМ) ломом по пусковой разбирает её так же, как Shift + ПКМ ломом
     * (предмет установки возвращается игроку, аппарат на направляющей выпадает предметом).
     * Любой другой урон (в том числе удары руками) отнимает здоровье [WingDroneConfig.LAUNCHER_MAX_HEALTH]; когда оно кончается,
     * установка ломается как миномёт: выпадает предмет установки, а аппарат на направляющей взрывается.
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (this.level().isClientSide || this.isRemoved || destroyed) return false
        val attacker = source.directEntity as? Player
        val stack = attacker?.mainHandItem
        if (attacker != null && stack != null && stack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            if (isLinked()) unlinkMonitor()
            if (isEngineRunning()) stopEngine(false)
            this.level().playSound(
                null, this.x, this.y, this.z,
                ModSounds.WING_DRONE_LAUNCHER_FOLD.get(), SoundSource.NEUTRAL, 1f, 1f
            )
            ItemHandlerHelper.giveItemToPlayer(attacker, ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get()))
            if (!attacker.abilities.instabuild) {
                stack.hurtAndBreak(1, attacker) { it.broadcastBreakEvent(InteractionHand.MAIN_HAND) }
            }
            // Аппарат на направляющей выпадает предметом в remove()
            this.discard()
            return true
        }
        if (isInvulnerableTo(source) || source.`is`(ModTags.DamageTypes.VEHICLE_IMMUNE)) return false
        if (amount <= 0f) return false
        damageTaken += amount
        if (damageTaken >= getMaxHealth()) {
            destroyLauncher()
        } else {
            this.level().playSound(null, this.x, this.y, this.z, SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 0.4f, 1.8f)
            (this.level() as? ServerLevel)?.sendParticles(ParticleTypes.CRIT, this.x, this.y + 0.5, this.z, 6, 0.4, 0.2, 0.4, 0.15)
        }
        return true
    }

    /**
     * Здоровье кончилось (например, сломали руками): установка разрушена, как миномёт. Предмет установки выпадает целым
     * (с задержкой подбора). Аппарат на направляющей при этом взрывается, как любой сбитый аппарат; взрыв происходит
     * до выпадения предмета, чтобы не уничтожить его. Бережно разобрать установку (аппарат возвращается предметом) можно только ломом.
     */
    private fun destroyLauncher() {
        if (destroyed) return
        destroyed = true
        if (isLinked()) unlinkMonitor()
        if (isEngineRunning()) stopEngine(false)
        if (hasDrone()) explodeDroneOnRail()
        this.level().playSound(null, this.x, this.y, this.z, SoundEvents.ANVIL_BREAK, SoundSource.NEUTRAL, 1f, 0.8f)
        (this.level() as? ServerLevel)?.sendParticles(ParticleTypes.LARGE_SMOKE, this.x, this.y + 0.5, this.z, 20, 0.5, 0.3, 0.5, 0.05)
        this.spawnAtLocation(ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get()), 0.5f)
        this.discard()
    }

    override fun getPickResult(): ItemStack? {
        return ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get())
    }

    companion object {
        /**
         * Положение начала координат модели аппарата на рельсе относительно оси направляющей, пиксели модели (до наклона):
         * вперёд 22.4 (DRONE_Z -6.4 при оси z = 16), по высоте -3.5 (DRONE_Y -3.3 плюс сдвиг масштаба 0.6 вокруг y = 12, минус ось y = 5).
         * Формулы: DRONE_REL_F = 16 - DRONE_Z, DRONE_REL_Y = DRONE_Y + 12 * (1 - 0.6) - 5 (см. WingDroneLauncherRenderer).
         */
        private const val DRONE_REL_F = 22.4
        private const val DRONE_REL_Y = -3.5
        private const val PIVOT_BACK_PX = 16.0
        private const val PIVOT_HEIGHT_PX = 5.0

        // Геометрия коллизий (пиксели wing_drone_launcher.geo.json)
        private const val RAIL_REAR_Z = 18.0
        private const val RAIL_FRONT_Z = -21.2
        private const val RAIL_HALF_W = 4.7
        private const val BIPOD_HALF_W = 7.7
        private const val RAIL_SEGMENTS = 8
        /** Половина высоты бокса прицела над плитой, блоков: полная высота 1.4, как у миномёта. */
        private const val PAD_HALF_HEIGHT = 0.7

        /**
         * Установка по результату прицеливания: сама сущность или любая её твёрдая часть. Прицел мода не отбрасывает части
         * (они не OBB-сущности и ловятся обычной коробкой), поэтому без этого наведение на плиту иногда давало часть, а не установку.
         */
        @JvmStatic
        fun fromTrace(entity: Entity?): WingDroneLauncherEntity? = when (entity) {
            is WingDroneLauncherEntity -> entity
            is WingDroneLauncherPart -> entity.launcher
            else -> null
        }

        /** Основание + сошки + участки рельсы. */
        private const val PART_COUNT = 2 + RAIL_SEGMENTS

        /** Масштаб модели аппарата на рельсе (как DRONE_SCALE в WingDroneLauncherRenderer). */
        private const val DRONE_SCALE = 0.6

        /** Минимальная полувысота OBB тонкого крыла для клика/прицела, пиксели рельсы. */
        private const val DRONE_OBB_MIN_HALF_HEIGHT_PX = 1.6

        /** Допуск по высоте, при котором считаем, что существо стоит на аппарате, блоков. */
        private const val STEP_ON_TOLERANCE = 0.06

        /**
         * Твёрдые коробки аппарата в пикселях его модели: x0, x1, y0, y1, z0, z1 (нос в -z, хвост в +z). Если коробка не
         * пересекает ось x = 0, она зеркалится на вторую сторону. Фюзеляж разбит вдоль оси, консоль крыла полосами по размаху:
         * у стреловидного крыла передняя кромка уходит назад, поэтому полосы лежат плотнее, чем одна общая коробка.
         * Значения сняты с wing_drone.geo.json (тело x +-3.3, y 9..17.1, z -31.9..36.15; крыло x 2.4..20, z -10.5..32.4).
         */
        private val DRONE_SOLID_BOXES = arrayOf(
            doubleArrayOf(-3.3, 3.3, 9.0, 17.1, -31.9, -14.0),
            doubleArrayOf(-3.3, 3.3, 9.0, 17.1, -14.0, 4.0),
            doubleArrayOf(-3.3, 3.3, 9.0, 17.1, 4.0, 22.0),
            doubleArrayOf(-3.3, 3.3, 9.0, 17.1, 22.0, 36.15),
            doubleArrayOf(2.4, 6.0, 10.8, 12.4, -10.5, 32.4),
            doubleArrayOf(6.0, 10.0, 10.8, 12.4, -6.9, 32.4),
            doubleArrayOf(10.0, 14.0, 10.8, 12.4, -1.9, 32.4),
            doubleArrayOf(14.0, 18.0, 10.8, 12.4, 3.2, 32.4),
            doubleArrayOf(18.0, 20.0, 4.6, 19.4, 8.2, 32.4)
        )

        /** Фюзеляж 4 части + 5 полос крыла на каждую из двух сторон. */
        private const val DRONE_PART_COUNT = 4 + 5 * 2
        /** Твёрдые части не ниже этого (блоков над землёй): выше шага игрока 0.6, на установку нельзя «шагнуть». */
        private const val MIN_SOLID_HEIGHT = 0.65
        /** Допуск проверки места при установке, блоков. */
        private const val PLACEMENT_MARGIN = 0.02

        /** Сколько блоков после конца рельсы путь должен быть свободен для взлёта. */
        private const val LAUNCH_CLEARANCE = 3.0

        /** 1,6 с анимации deploy плюс запас, чтобы не обрезать последние кадры. */
        const val DEPLOY_DURATION = 36

        /** Секунды анимации раскладывания, между которыми направляющая поднимается из горизонтали в рабочий угол. */
        private const val DEPLOY_RISE_START = 0.15f
        private const val DEPLOY_RISE_END = 0.85f

        /** Наклон направляющей, зашитый в модель (кость rail повёрнута на 16 градусов). */
        const val BASE_ELEVATION = 16f

        /** Допустимый дополнительный подъём направляющей сверх базового наклона, градусы. */
        const val MIN_EXTRA_PITCH = -6f
        const val MAX_EXTRA_PITCH = 24f

        /** Скорость приводов, градусов в тик. */
        // Закон наведения как у миномёта (MortarEntity.travel): за тик проходится половина оставшегося угла,
        // но не больше 20 градусов за тик, и по курсу, и по возвышению.
        private const val AIM_APPROACH = 0.5f
        const val MAX_YAW_SPEED = 20f
        const val MAX_PITCH_SPEED = 20f
        private const val ANGLE_EPSILON = 0.05f

        /**
         * Сколько тиков длится анимация насаживания аппарата на направляющую (появление, рост, опускание на упоры).
         * 30 тиков = 1.5 с, как анимация закладывания снаряда в миномёт (mortar.animation animation.main.fire, 1.5 с); пока она идёт, двигатель запустить нельзя (см. getDroneSettle).
         */
        const val DRONE_SETTLE_TICKS = 30
        /** Клиентский счётчик посадки пересинхронизируется с сервером, если расходится больше чем на столько тиков. */
        private const val SETTLE_RESYNC_TICKS = 8

        @JvmField
        val DEPLOY_TICKS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val TARGET_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val TARGET_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val AIM_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val AIM_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val MOVING_YAW: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val MOVING_PITCH: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val HAS_DRONE: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val DRONE_TICKS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val ENGINE_TICKS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        const val NO_CONTROLLER = "none"

        /** Мощность двигателя аппарата на направляющей, проценты 0..100 (синхронизируется для HUD монитора). */
        @JvmField
        val RAIL_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        /** Доля оборотов винта при мощности 0%: почти стоит. Дальше обороты растут прямо пропорционально мощности. */
        private const val PROPELLER_MIN_FACTOR = 0.04f

        /**
         * Множитель скорости вращения винта (0..1) для мощности в процентах; общий для пусковой и летящего аппарата.
         * Почти прямая пропорциональность: на 40% (взлёт) винт вертится в 2,5 раза медленнее, чем на 100%, на 70% в 1,4 раза.
         */
        @JvmStatic
        fun propellerSpeedFactor(powerPercent: Int): Float =
            PROPELLER_MIN_FACTOR + (1f - PROPELLER_MIN_FACTOR) * powerPercent.coerceIn(0, 100) / 100f

        /** Мощность по умолчанию на направляющей. */
        const val RAIL_POWER_START = 0

        /** Мощность, с которой аппарат отрывается от направляющей и взлетает (на ней он медленный). */
        const val TAKEOFF_POWER = 40

        /** Изменение мощности за тик при зажатой клавише (0 -> 40 за 3,3 секунды, как раскрутка винта). */
        private const val RAIL_POWER_STEP = 0.6

        @JvmField
        val CONTROLLER: EntityDataAccessor<String> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.STRING)

        /** Раскрутка винта 3 секунды, как в анимации engine_start и звуке wing_drone_engine_start. */
        const val ENGINE_SPINUP_TICKS = 60

        /** Сколько тиков после раскрутки винта дым остаётся усиленным (2 секунды), потом становится обычным. */
        private const val EXHAUST_STRONG_EXTRA_TICKS = 40

        /** С какого тика двигателя начинает нарастать цикл звука (чтобы сменить звук запуска). */
        const val ENGINE_LOOP_FADE_START = 45

        /** Скорость винта на полных оборотах, градусов в тик (2400 °/с). */
        const val PROPELLER_MAX_SPEED = 120.0

        /** Как быстро (доля разницы за тик) винт выходит на обороты новой мощности. */
        private const val PROPELLER_POWER_SMOOTHING = 0.15f

        /** Верхняя граница счётчика, чтобы он не рос бесконечно. */
        private const val ENGINE_TICKS_CAP = 1_000_000

        private val ENGINE: RawAnimation = RawAnimation.begin().thenLoop("animation.wing_drone_launcher.engine_start")

        private val PLACE_DRONE: RawAnimation = RawAnimation.begin().thenPlay("animation.wing_drone_launcher.place_drone")

        private val IDLE: RawAnimation = RawAnimation.begin().thenLoop("animation.wing_drone_launcher.idle")

        private val DEPLOY: RawAnimation = RawAnimation.begin()
            .thenPlay("animation.wing_drone_launcher.deploy")
            .thenLoop("animation.wing_drone_launcher.idle")
    }
}
