package com.atsuishio.superbwarfare.entity.misc

import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneLauncherClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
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
import kotlin.math.sqrt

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
 *  - ПКМ ключом запуска по установке с аппаратом: включить двигатель, мощность растёт с 0 до 30% (повторно: выключить);
 *  - Взлёт только из монитора: Ctrl добавляет мощность, при 60% аппарат взлетает сам;
 *  - Shift + ПКМ ломом: снять аппарат, а если его нет, забрать саму установку.
 *
 * Аппарат на направляющей хранится как состояние установки (HAS_DRONE) и рисуется её рендерером
 * на кости rail, поэтому всегда точно следует за наведением. Отдельной сущностью он станет при запуске.
 */
open class WingDroneLauncherEntity(type: EntityType<out WingDroneLauncherEntity>, level: Level) : Entity(type, level),
    GeoEntity, OBBEntity {

    // Two oriented collision volumes: the square fixed base and the long rotating rail/bipod assembly.
    private val baseCollisionObb = OBB(Vector3d(), Vector3d(0.52, 0.12, 0.52), Quaterniond(), OBB.Part.BODY)
    private val railCollisionObb = OBB(Vector3d(), Vector3d(0.55, 0.58, 1.40), Quaterniond(), OBB.Part.BODY)
    private val launcherCollisionObbs = mutableListOf(baseCollisionObb, railCollisionObb)

    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    // Текущие углы платформы по состоянию на конец прошлого тика (для плавной отрисовки)
    private var aimYawO = 0f
    private var aimPitchO = 0f
    private var aimYaw = 0f
    private var aimPitch = 0f
    private var anglesInitialized = false

    // Здоровье (только сервер). Хранится как «полученный урон», чтобы смена max_health в конфиге не лечила и не убивала установку.
    private var damageTaken = 0f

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
     * Твёрдая, как блок: игроки, мобы и техника не проходят сквозь установку (так же, как у миномёта).
     * Сам аппарат на направляющей коллизий не создаёт, он лишь часть этой сущности.
     */
    override fun canBeCollidedWith(): Boolean {
        return !this.isRemoved
    }

    /** Игроки и мобы должны физически упираться в установку, а не только попадать по ней при наведении. */
    override fun isPushable(): Boolean = !this.isRemoved

    override fun canCollideWith(other: Entity): Boolean =
        !this.isRemoved && other.isPushable

    fun isDeployed(): Boolean = this.entityData.get(DEPLOY_TICKS) >= DEPLOY_DURATION

    /** Лежит ли «Wing Drone» на направляющей. */
    fun hasDrone(): Boolean = this.entityData.get(HAS_DRONE)

    /** Мощность двигателя на направляющей в процентах: 30 при входе в монитор, взлёт с [TAKEOFF_POWER]. */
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
        val ticks = this.entityData.get(DRONE_TICKS)
        if (ticks >= DRONE_SETTLE_TICKS) return 1f
        return Mth.clamp((ticks + partialTick) / DRONE_SETTLE_TICKS, 0f, 1f)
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
        // На холостом ходу (30%) винт вертится на 40% оборотов; во время раскрутки мощность растёт с 0, а обороты - по кривой раскрутки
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
     * включён режим управления и двигатель запущен. Эту проверку использует сетевое управление полётом.
     */
    fun canBeControlledBy(player: Player): Boolean {
        if (!hasDrone() || !isEngineRunning() || getController() != player.stringUUID) return false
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

    /** Включает или выключает камеру на аппарате, стоящем на направляющей (нужен работающий двигатель). */
    private fun toggleCamera(player: Player, tag: net.minecraft.nbt.CompoundTag): InteractionResult {
        if (tag.getBoolean(WingDroneMonitorItem.USING)) {
            tag.putBoolean(WingDroneMonitorItem.USING, false)
        } else {
            tag.putBoolean(WingDroneMonitorItem.USING, true)
            // Мощность не сбрасывается: у запущенного двигателя она уже на холостых 30%, для взлёта её нужно поднять до TAKEOFF_POWER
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

    /**
     * Collision OBBs follow the actual geometry: the fixed square base follows entity yaw,
     * while the rail and deployed bipod follow the independently aimed platform yaw.
     * The dimensions are derived from wing_drone_launcher.geo.json (pixel units / 16).
     */
    override fun getOBBs(): MutableList<OBB> {
        baseCollisionObb.setCenter(Vector3d(x, y + 0.08, z))
        baseCollisionObb.updateRotation(Quaterniond().rotateY(Math.toRadians(-yRot.toDouble())))
        railCollisionObb.setCenter(Vector3d(x, y + 0.06, z))
        railCollisionObb.updateRotation(Quaterniond().rotateY(Math.toRadians(-getAimYaw(1f).toDouble())))
        return launcherCollisionObbs
    }

    /** Broad-phase entity AABB is the union of the two OBBs; narrow-phase uses SAT below. */
    private fun refreshLauncherCollisionBox() {
        val boxes = getOBBs().map { OBB.getWorldAABB(it) }
        this.boundingBox = AABB(
            minOf(boxes[0].minX, boxes[1].minX), minOf(boxes[0].minY, boxes[1].minY), minOf(boxes[0].minZ, boxes[1].minZ),
            maxOf(boxes[0].maxX, boxes[1].maxX), maxOf(boxes[0].maxY, boxes[1].maxY), maxOf(boxes[0].maxZ, boxes[1].maxZ)
        )
    }

    /**
     * Static-launcher equivalent of Superb Warfare's VehicleMotionUtils.supportEntities:
     * SAT/MTV resolves players and mobs against the same OBB geometry used by mortar vehicles.
     * Player collisions run on both logical sides; non-player entities are resolved server-side.
     */
    private fun resolveNearbyEntityCollisions() {
        val obbs = getOBBs()
        val broad = boundingBox.inflate(0.35)
        val candidates = level().getEntities(
            EntityTypeTest.forClass(Entity::class.java), broad
        ) { other ->
            other !== this && other.isAlive && !other.noPhysics && other.vehicle == null && other !is Projectile
        }

        for (other in candidates) {
            if (other is Player && other.isSpectator) continue
            if (level().isClientSide && other !is Player) continue

            repeat(4) {
                var bestMtv: Vector3d? = null
                var bestLengthSqr = 0.0
                for (obb in obbs) {
                    val mtv = OBB.computeObbAabbMtv(obb, other.boundingBox) ?: continue
                    val lengthSqr = mtv.x * mtv.x + mtv.y * mtv.y + mtv.z * mtv.z
                    if (lengthSqr > bestLengthSqr) {
                        bestLengthSqr = lengthSqr
                        bestMtv = mtv
                    }
                }
                val mtv = bestMtv ?: return@repeat
                if (bestLengthSqr < 0.0001) return@repeat

                val length = sqrt(bestLengthSqr)
                val nx = -mtv.x / length
                val ny = -mtv.y / length
                val nz = -mtv.z / length
                val extra = 0.02
                val pushX = -mtv.x + nx * extra
                var pushY = -mtv.y + ny * extra
                val pushZ = -mtv.z + nz * extra
                if (pushY < 0.0 && other.onGround()) pushY = 0.0

                other.setPos(other.x + pushX, other.y + pushY, other.z + pushZ)
                if (ny > 0.5) {
                    val velocity = other.deltaMovement
                    if (velocity.y < 0.0) other.deltaMovement = Vec3(velocity.x, 0.0, velocity.z)
                    other.setOnGround(true)
                    other.fallDistance = 0f
                } else {
                    val velocity = other.deltaMovement
                    val into = velocity.x * nx + velocity.y * ny + velocity.z * nz
                    if (into > 0.0) {
                        other.deltaMovement = Vec3(
                            velocity.x - nx * into,
                            velocity.y - ny * into,
                            velocity.z - nz * into
                        )
                    }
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
        this.move(MoverType.SELF, this.deltaMovement)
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
        } else {
            WingDroneLauncherClient.tickDriveSounds(this)
            tickPropeller()
            tickExhaust()
        }

        this.aimYaw = this.entityData.get(AIM_YAW)
        this.aimPitch = this.entityData.get(AIM_PITCH)
        refreshLauncherCollisionBox()
        resolveNearbyEntityCollisions()
    }

    /**
     * Дым из трубы аппарата на направляющей (только клиент). Пока двигатель запускается и ещё некоторое время после
     * раскрутки дыма больше, потом он затихает до обычного, как в полёте.
     */
    private fun tickExhaust() {
        if (!hasDrone() || !isEngineRunning() || getDroneSettle(1f) < 1f) return
        val yaw = getAimYaw(1f)
        val elevation = getElevation(1f)
        // Оси корпуса на рельсе: вперёд вдоль направляющей, вверх перпендикулярно ей
        val forward = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation, yaw)
        val up = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation - 90f, yaw)
        val start = railStartPosition(yaw, elevation)
        val muzzle = start
            .subtract(forward.scale(WingDroneExhaustClient.BACK))
            .add(up.scale(WingDroneExhaustClient.UP))
        val strong = getEngineTicks() <= ENGINE_SPINUP_TICKS + EXHAUST_STRONG_EXTRA_TICKS
        WingDroneExhaustClient.emit(this.level(), muzzle, forward.scale(-1.0), Vec3.ZERO, strong, tickCount)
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

    /** Мощность холостого хода при работающем двигателе: за время раскрутки винта растёт с 0 до [RAIL_POWER_START]. */
    private fun idlePower(): Double =
        if (isEngineRunning()) RAIL_POWER_START * getEngineSpin(0f).toDouble() else 0.0

    /**
     * Мощность аппарата на направляющей. Ключ запуска заводит двигатель, и за время раскрутки винта мощность растёт
     * с 0 до 30%. Пока оператор в мониторе, Ctrl добавляет её, Shift убавляет; достигнув [TAKEOFF_POWER] (после раскрутки),
     * аппарат начинает разбег по направляющей и взлетает с этой мощностью. Выход из монитора мощность не меняет.
     * Без монитора аппарат взлететь не может.
     */
    private fun tickRailPower() {
        val level = this.level()
        if (!hasDrone() || !isEngineRunning()) {
            railThrottleInput = 0
            setRailPower(0.0)
            return
        }
        // Пока винт раскручивается, мощность не ниже достигнутой раскруткой (растёт с 0 до 30%)
        if (getEngineTicks() < ENGINE_SPINUP_TICKS) setRailPower(railPowerExact.coerceAtLeast(idlePower()))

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
        if (getEngineTicks() < ENGINE_SPINUP_TICKS) setRailPower(railPowerExact.coerceAtLeast(idlePower()))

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

        // Ключ запуска: включает и выключает двигатель
        if (stack.`is`(ModItems.WING_DRONE_START_KEY.get())) {
            if (!isDeployed()) return InteractionResult.PASS
            if (!level.isClientSide) {
                if (!hasDrone()) {
                    player.displayClientMessage(
                        Component.translatable("tips.superbwarfare.wing_drone_launcher.need_drone"), true
                    )
                } else if (isEngineRunning()) {
                    stopEngine(true)
                } else {
                    startEngine()
                }
            }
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
     * Любой другой урон отнимает здоровье [WingDroneConfig.LAUNCHER_MAX_HEALTH]; когда оно кончается,
     * установка разрушается (предмет установки не возвращается, аппарат на направляющей выпадает предметом).
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (this.level().isClientSide || this.isRemoved) return false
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

    /** Здоровье кончилось: установка разрушена. Аппарат на направляющей выпадает предметом в remove(). */
    private fun destroyLauncher() {
        if (isLinked()) unlinkMonitor()
        if (isEngineRunning()) stopEngine(false)
        this.level().playSound(null, this.x, this.y, this.z, SoundEvents.ANVIL_BREAK, SoundSource.NEUTRAL, 1f, 0.8f)
        (this.level() as? ServerLevel)?.sendParticles(ParticleTypes.LARGE_SMOKE, this.x, this.y + 0.5, this.z, 20, 0.5, 0.3, 0.5, 0.05)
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
         * 40 тиков = 2 с; пока она идёт, двигатель запустить нельзя (см. getDroneSettle).
         */
        const val DRONE_SETTLE_TICKS = 40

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

        /** Доля оборотов винта при нулевой мощности: на 30% винт крутится заметно медленнее, на 100% на полных оборотах. */
        private const val PROPELLER_MIN_FACTOR = 0.15f

        /** Множитель скорости вращения винта (0..1) для мощности в процентах; общий для пусковой и летящего аппарата. */
        @JvmStatic
        fun propellerSpeedFactor(powerPercent: Int): Float =
            PROPELLER_MIN_FACTOR + (1f - PROPELLER_MIN_FACTOR) * powerPercent.coerceIn(0, 100) / 100f

        /** Мощность в момент входа в монитор. */
        const val RAIL_POWER_START = 30

        /** Мощность, с которой аппарат отрывается от направляющей и взлетает. */
        const val TAKEOFF_POWER = 60

        /** Изменение мощности за тик при зажатой клавише (30 -> 60 за 2,5 секунды). */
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
        private const val PROPELLER_POWER_SMOOTHING = 0.08f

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
