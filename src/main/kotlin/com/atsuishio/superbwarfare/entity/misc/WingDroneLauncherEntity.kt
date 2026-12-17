package com.atsuishio.superbwarfare.entity.misc

import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneLauncherClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.GeoVehicleEntity
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.network.chat.Component
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.sounds.SoundSource
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Entity.RemovalReason
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.MoverType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.ChatFormatting
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraftforge.common.capabilities.ForgeCapabilities
import net.minecraftforge.items.ItemHandlerHelper
import net.minecraftforge.network.NetworkHooks
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.core.`object`.PlayState
import kotlin.math.abs

/**
 * Пусковая установка «Wing Drone» (этапы 1-5).
 *
 * Транспорт Superb Warfare ([GeoVehicleEntity] -> VehicleEntity), как миномёт и сам [WingDroneEntity]; параметры базового транспорта
 * (тип, двигатель, масса) берутся из data/superbwarfare/sbw/vehicles/wing_drone_launcher.json. Всё своё поведение установки
 * (наведение, рельса, аппарат) переопределено ниже; физика, урон, разрушение, инвентарь и твёрдость (OBB, supportEntities) идут через базу,
 * отключены только crushEntities и регенерация. Ставится предметом (как миномёт), стоит на земле,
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
open class WingDroneLauncherEntity(type: EntityType<out WingDroneLauncherEntity>, level: Level) : GeoVehicleEntity(type, level) {

    // Хитбокс и коллизия: одна ровная коробка вокруг всей модели (основание, платформа, рельса, сошки, аппарат), как у миномёта.
    // Части по кубам wing_drone_launcher.geo.json нужны только для расчёта её размеров и для аппарата (droneObbs).
    // Твёрдой её делает сама сущность: после каждого тика её коробка равна этому блоку, а canBeCollidedWith() = true (как у миномёта).
    private var allObbs = ArrayList<OBB>()
    private var droneObbs: List<OBB> = emptyList()
    private var poseKey: List<Long> = emptyList()

    // Текущие углы платформы по состоянию на конец прошлого тика (для плавной отрисовки)
    private var aimYawO = 0f
    private var aimPitchO = 0f
    private var aimYaw = 0f
    private var aimPitch = 0f
    private var anglesInitialized = false

    // Здоровье: общее здоровье транспорта (VehicleEntity.health, синхронизируется само), максимум из конфига (getMaxHealth ниже).

    /** Установка уже разрушена (повторные удары и взрыв собственного аппарата её не обрабатывают второй раз). */
    private var destroyed = false

    /**
     * Игровое время, до которого установка не получает урон от взрывов: после взрыва собственного аппарата на рельсе она не должна
     * разрушаться сама (иначе вместе с аппаратом пропадает и установка, и её предмет не выпадает).
     */
    private var selfBlastUntil = 0L

    /**
     * Последний полученный урон был взрывом аппарата Wing Drone (своего на рельсе или любого летящего). Если установка разрушена таким
     * взрывом, предмет установки не выпадает, независимо от того, был ли на ней аппарат.
     */
    private var lastHitDroneBlast = false

    // Клиент: запущен ли цикл звука двигателя
    @JvmField
    var engineSoundPlaying = false

    init {
        // Коробка сущности нарочно маленькая (0.8 x 1.4, по ней идёт коллизия), а модель с рельсой и аппаратом занимает около 3 блоков
        // и ещё наклоняется/поворачивается. Ванильное отсечение по обзору (frustum culling) судит по этой маленькой коробке (+0.5) и
        // перестаёт рисовать модель, хотя сущность на месте: коллизия и выбор мышью остаются, а модели нет. Как у остальной
        // стационарной техники мода (AutoAimableEntity), отсечение выключаем.
        this.noCulling = true
    }

    constructor(level: Level, yRot: Float) : this(ModEntities.WING_DRONE_LAUNCHER.get(), level) {
        this.yRot = yRot
        this.yRotO = yRot
        this.entityData.set(TARGET_YAW, yRot)
        this.entityData.set(AIM_YAW, yRot)
    }

    override fun registerControllers(data: AnimatableManager.ControllerRegistrar) {
        // Базовая поза. Раскладывание ножек считается в модели по тем же тикам, что и подъём рельсы
        data.add(AnimationController<WingDroneLauncherEntity>(this, "main", 0) { state ->
            state.setAndContinue(IDLE)
        })
        // Одноразовая анимация смыкания зацепов при установке аппарата (запускается с сервера)
        // Вибрация двигателя считается в рендерере: она плавно нарастает и затихает вместе с винтом
        data.add(
            AnimationController<WingDroneLauncherEntity>(this, "drone", 0) { PlayState.STOP }
                .triggerableAnim("place_drone", PLACE_DRONE)
        )
    }

    /** Сервер: содержимое инвентаря менялось, нужно сразу проверить батареи, не дожидаясь периода опроса. */
    private var chargeCheckDirty = false
    /** Тик, когда в последний раз играл звук заправки (чтобы при зарядке из инвентаря он не повторялся каждый тик). */
    private var lastRefuelSoundTick = Long.MIN_VALUE / 2

    /**
     * Инвентарь пусковой (Shift+E, пока аппарат лежит на рельсе), как у A-10: в него кладут батареи, а пусковая сама
     * вытягивает из них энергию в бак аппарата (см. [tickInventoryCharge]). Остальные предметы просто хранятся.
     * Хранилище и окно общие с транспортом базы: VehicleContainerType "Mini" (1 x 9) в wing_drone_launcher.json,
     * VehicleEntity.inventory / getItem / setItem и MiniVehicleContainerMenu.
     */

    /** Базовый транспорт вызывает setChanged() при любом изменении контейнера: сразу проверяем батареи, не дожидаясь периода опроса. */
    override fun setChanged() {
        super.setChanged()
        chargeCheckDirty = true
    }

    /** Пока идёт VehicleEntity.interact(), общее окно по Shift + ПКМ не открываем: Shift + ПКМ у пусковой поворачивает платформу. */
    private var suppressMenu = false

    override fun hasMenu(): Boolean = !suppressMenu && super.hasMenu()

    /** То же окно контейнера базы, но с названием пусковой. */
    override fun openMenu(player: Player) {
        if (player is ServerPlayer) {
            NetworkHooks.openScreen(
                player,
                SimpleMenuProvider(
                    { containerId, inv, p -> createMenu(containerId, inv, p) },
                    Component.translatable("container.superbwarfare.wing_drone_launcher")
                )
            ) { buf -> buf.writeInt(this.id) }
        }
    }

    override fun defineSynchedData() {
        super.defineSynchedData()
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
        this.entityData.define(ENGINE_TEMP, WingDroneEntity.TEMP_AT_LAUNCH.toInt())
        this.entityData.define(CONTROLLER, NO_CONTROLLER)
        this.entityData.define(DRONE_ENERGY, 0)
        this.entityData.define(DRONE_CAPACITY, 0)
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        if (compound.contains("DeployTicks")) this.entityData.set(DEPLOY_TICKS, compound.getInt("DeployTicks"))
        if (compound.contains("TargetYaw")) this.entityData.set(TARGET_YAW, compound.getFloat("TargetYaw"))
        if (compound.contains("TargetPitch")) this.entityData.set(TARGET_PITCH, compound.getFloat("TargetPitch"))
        if (compound.contains("AimYaw")) this.entityData.set(AIM_YAW, compound.getFloat("AimYaw"))
        if (compound.contains("AimPitch")) this.entityData.set(AIM_PITCH, compound.getFloat("AimPitch"))
        if (compound.contains("Controller")) this.entityData.set(CONTROLLER, compound.getString("Controller"))
        // Старые сохранения хранили «полученный урон»: переводим в общее здоровье транспорта
        if (!compound.contains("Health") && compound.contains("DamageTaken")) {
            this.health = (getMaxHealth() - compound.getFloat("DamageTaken").coerceAtLeast(0f)).coerceAtLeast(1f)
        }
        if (compound.contains("DroneEnergy")) this.entityData.set(DRONE_ENERGY, compound.getInt("DroneEnergy").coerceAtLeast(0))
        // Ключ "Inventory" занят контейнером базового транспорта (compound), поэтому инвентарь пусковой хранится отдельно;
        // старые сохранения держали его списком под "Inventory"
        // Теперь инвентарь хранит общий контейнер базы (ключ "Inventory", compound). Старые сохранения перекладываем в него.
        val legacyList = when {
            compound.contains("LauncherInventory", Tag.TAG_LIST.toInt()) ->
                compound.getList("LauncherInventory", Tag.TAG_COMPOUND.toInt())
            compound.contains("Inventory", Tag.TAG_LIST.toInt()) ->
                compound.getList("Inventory", Tag.TAG_COMPOUND.toInt())
            else -> null
        }
        if (legacyList != null) {
            val legacy = SimpleContainer(INVENTORY_SIZE)
            legacy.fromTag(legacyList)
            for (i in 0 until INVENTORY_SIZE) {
                val stack = legacy.getItem(i)
                if (!stack.isEmpty) this.setItem(i, stack.copy())
            }
        }
        if (compound.getBoolean("HasDrone")) {
            this.entityData.set(HAS_DRONE, true)
            // Уже установленный аппарат после загрузки лежит на месте, без анимации опускания
            this.entityData.set(DRONE_TICKS, DRONE_SETTLE_TICKS)
            // Двигатель после загрузки продолжает работать на полных оборотах, без повторной раскрутки
            if (compound.contains("EngineTemp")) launcherTemp = compound.getDouble("EngineTemp")
            if (compound.getBoolean("EngineRunning")) {
                this.entityData.set(ENGINE_TICKS, ENGINE_SPINUP_TICKS + 1)
                // Мощность восстанавливается, иначе после перезагрузки чанка двигатель работал бы на 0%
                setRailPower(if (compound.contains("RailPower")) compound.getDouble("RailPower") else RAIL_POWER_START.toDouble())
            }
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putInt("DeployTicks", this.entityData.get(DEPLOY_TICKS))
        compound.putFloat("TargetYaw", this.entityData.get(TARGET_YAW))
        compound.putFloat("TargetPitch", this.entityData.get(TARGET_PITCH))
        compound.putFloat("AimYaw", this.entityData.get(AIM_YAW))
        compound.putFloat("AimPitch", this.entityData.get(AIM_PITCH))
        compound.putBoolean("HasDrone", this.entityData.get(HAS_DRONE))
        compound.putBoolean("EngineRunning", isEngineRunning())
        compound.putDouble("RailPower", railPowerExact)
        compound.putDouble("EngineTemp", launcherTemp)
        compound.putString("Controller", this.entityData.get(CONTROLLER))
        compound.putInt("DroneEnergy", this.entityData.get(DRONE_ENERGY))
    }

    override fun isPickable(): Boolean {
        return !this.isRemoved
    }

    /**
     * Установка твёрдая как миномёт: обычная ванильная коллизия по коробке сущности. После каждого тика эта коробка равна
     * невидимому блоку вокруг всей модели (см. конец [tick]), поэтому в неё упираются игроки и мобы, и на неё можно встать.
     */
    override fun canBeCollidedWith(): Boolean = !this.isRemoved

    /** Установку нельзя сдвинуть толчком: она стоит на месте, как миномёт на опорной плите. */
    override fun isPushable(): Boolean = false

    /** Взрывы не считают установку целью, пока идёт взрыв её собственного аппарата (см. [selfBlastUntil]). */
    override fun ignoreExplosion(): Boolean = this.level().gameTime < selfBlastUntil || super.ignoreExplosion()

    override fun canCollideWith(other: Entity): Boolean = !this.isRemoved && (other.isPushable || other is WingDroneLauncherEntity)

    fun isDeployed(): Boolean = this.entityData.get(DEPLOY_TICKS) >= DEPLOY_DURATION

    /** Лежит ли «Wing Drone» на направляющей. */
    fun hasDrone(): Boolean = this.entityData.get(HAS_DRONE)

    /** Мощность двигателя на направляющей в процентах: по умолчанию 0, взлёт с [TAKEOFF_POWER]. */
    fun getRailPower(): Int = this.entityData.get(RAIL_POWER)

    /** Температура двигателя аппарата на направляющей, °C (клиент и сервер). Греется, пока двигатель работает, и переходит в аппарат при взлёте. */
    fun getEngineTemp(): Int = this.entityData.get(ENGINE_TEMP)

    /** Сервер: точная температура двигателя. */
    private var launcherTemp = WingDroneEntity.TEMP_AT_LAUNCH

    /** Сервер: температура двигателя на пусковой на один тик (прогрев в работе, остывание без неё). */
    private fun tickEngineTemp() {
        if (this.level().isClientSide) return
        val air = WingDroneEntity.airTemperature(this.level(), this.blockPosition())
        launcherTemp = WingDroneEntity.stepEngineTemp(launcherTemp, air, isEngineRunning(), railPowerExact / 100.0)
        val shown = Math.round(launcherTemp).toInt()
        if (shown != this.entityData.get(ENGINE_TEMP)) this.entityData.set(ENGINE_TEMP, shown)
    }

    /** Сервер: сброс температуры двигателя (аппарата нет, поставлен новый или он улетел): новый двигатель холодный. */
    private fun resetEngineTemp() {
        if (this.level().isClientSide) return
        launcherTemp = WingDroneEntity.TEMP_AT_LAUNCH
        val shown = Math.round(launcherTemp).toInt()
        if (shown != this.entityData.get(ENGINE_TEMP)) this.entityData.set(ENGINE_TEMP, shown)
    }

    /** Сервер: точное значение мощности (синхронизируется целым числом). */
    private var railPowerExact = 0.0
    private var railThrottleInput: Int = 0
    private var railInputTime = 0L

    /** Сервер: не пытаться взлететь повторно до этого игрового тика (после отказа «путь закрыт» сообщение не должно повторяться при зажатом Ctrl). */
    private var launchRetryTick = 0L

    /**
     * Запрос на взлёт по пробелу: нажатие запоминается на [LAUNCH_REQUEST_TICKS] тиков. Раньше условия (раскрутка винта 3 с, посадка аппарата,
     * мощность) проверялись молча в момент нажатия, и если хоть одно не выполнено, нажатие терялось: взлетало только со 2-3 раза.
     */
    private var launchRequestUntil = 0L
    private var lastPacketLaunchBit = false
    private var launchPressPending = false

    /** Сервер: двигатель заглох из-за пустого бака; пока не вернули рычаг на 0 или не зарядили бак, заново не заводится. */
    private var engineDiedNoEnergy = false
    private var noEnergyHintTick = 0L

    /** Пустой бак аппарата на рельсе (клиент и сервер): топливо включено, а энергии нет. */
    fun isTankEmpty(): Boolean = hasDrone() && this.entityData.get(DRONE_CAPACITY) > 0 && this.entityData.get(DRONE_ENERGY) <= 0

    /** Доля топлива в баке аппарата на рельсе, 0..100 (целых процентов), для сообщений. */
    private fun fuelPercent(): Int {
        val capacity = this.entityData.get(DRONE_CAPACITY)
        if (capacity <= 0) return 100
        return (this.entityData.get(DRONE_ENERGY).toLong() * 100L / capacity).toInt()
    }

    private fun setRailPower(value: Double) {
        railPowerExact = value.coerceIn(0.0, if (isTankEmpty()) NO_ENERGY_POWER_CAP else 100.0)
        val shown = railPowerExact.toInt()
        if (shown != this.entityData.get(RAIL_POWER)) this.entityData.set(RAIL_POWER, shown)
    }

    /**
     * Ввод оператора с монитора, пока аппарат лежит на направляющей (пакет WingDroneMovementMessage):
     * бит 16 (Ctrl) добавляет мощность, бит 32 (Shift) убавляет, как в полёте.
     */
    fun acceptRailInput(player: Player, keys: Short) {
        if (!canBeControlledBy(player)) return
        railThrottleInput = keys.toInt() and (16 or 32 or 64)
        railInputTime = this.level().gameTime
        // Фронт пробела запоминается по пакетам, а не по состоянию на тике сервера: два пакета (с битом и без) могут прийти за один тик,
        // и короткий тап пропадал бы
        val launchBit = (keys.toInt() and 64) != 0
        if (launchBit && !lastPacketLaunchBit) launchPressPending = true
        lastPacketLaunchBit = launchBit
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
    private var propSpeed = 0f
    private var propSpeedO = 0f
    private var propPowerFactor = propellerSpeedFactor(RAIL_POWER_START)

    /**
     * Угол поворота винта в градусах (с интерполяцией кадров). Раскрутка повторяет анимацию engine_start:
     * за 3 секунды винт разгоняется по кривой smootherstep до 2400 °/с (120 °/тик). Когда оператор в мониторе,
     * скорость вращения дополнительно зависит от мощности: чем она меньше, тем медленнее винт.
     */
    fun getPropellerAngle(partialTick: Float): Float = Mth.rotLerp(partialTick, propAngleO, propAngle)

    /** Клиент: обороты винта 0..1 с интерполяцией кадров (сила вибрации установки). */
    fun getPropellerSpeedFraction(partialTick: Float): Float =
        (Mth.lerp(partialTick, propSpeedO, propSpeed) / PROPELLER_MAX_SPEED.toFloat()).coerceIn(0f, 1f)

    /** Клиент, раз в тик: интегрирует скорость винта (раскрутка x множитель мощности). */
    private fun tickPropeller() {
        propAngleO = propAngle
        propSpeedO = propSpeed
        if (this.entityData.get(ENGINE_TICKS) <= 0) {
            // Двигатель выключен: винт выбегает по инерции и останавливается на том угле, где остановился
            // (раньше угол мгновенно сбрасывался в 0, и лопасти перескакивали)
            propSpeed *= PROPELLER_COAST_DECAY
            if (propSpeed < PROPELLER_COAST_MIN_SPEED) propSpeed = 0f
            propPowerFactor = propellerSpeedFactor(RAIL_POWER_START)
        } else {
            // Обороты винта прямо пропорциональны мощности (чем меньше, тем медленнее); во время раскрутки растут по кривой раскрутки
            var target = propellerSpeedFactor(getRailPower().coerceAtLeast(RAIL_POWER_START))
            // Без энергии винт еле вертится и подёргивается, пока двигатель не заглохнет
            if (isTankEmpty()) target *= NO_ENERGY_PROP_FACTOR * (0.7f + 0.3f * Mth.sin(propAngle * 0.05f))
            propPowerFactor += (target - propPowerFactor) * PROPELLER_POWER_SMOOTHING
            propSpeed = (PROPELLER_MAX_SPEED * getEngineSpin(0f) * propPowerFactor).toFloat()
        }
        propAngle = (propAngle + propSpeed) % 360f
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

    /**
     * Передача монитора другому игроку: управление переходит к тому, у кого теперь подключённый монитор.
     * Если прежний оператор всё ещё носит монитор, подключённый к этой установке (копия), передача отклоняется,
     * чтобы две копии не отбирали управление друг у друга. Вызывается с сервера из инвентарного тика монитора.
     */
    fun takeOverControl(player: Player): Boolean {
        val id = getController()
        if (id == player.stringUUID) return true
        if (id != NO_CONTROLLER) {
            val old = EntityFindUtil.findPlayer(this.level(), id)
            if (old != null && old !== player && (old.inventory.items + old.inventory.offhand).any {
                    it.item === ModItems.WING_DRONE_MONITOR.get() &&
                        it.tag?.getBoolean(WingDroneMonitorItem.LINKED) == true &&
                        it.tag?.getString(WingDroneMonitorItem.LINKED_LAUNCHER) == this.stringUUID
                }
            ) return false
        }
        this.entityData.set(CONTROLLER, player.stringUUID)
        return true
    }

    /** Разрывает подключение и очищает мониторы в инвентаре подключённого игрока. Аппарат не затрагивается. */
    private fun unlinkMonitor() {
        val id = getController()
        if (id == NO_CONTROLLER) return
        this.entityData.set(CONTROLLER, NO_CONTROLLER)
        val player = EntityFindUtil.findPlayer(this.level(), id) ?: return
        // Монитор мог оказаться и в левой руке (offhand не входит в inventory.items), как при запуске аппарата
        (player.inventory.items + player.inventory.offhand).filter { it.item === ModItems.WING_DRONE_MONITOR.get() }.forEach {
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
    fun getAimYaw(partialTick: Float): Float {
        // До первого тика (aimYaw ещё 0) берём синхронизированный курс: иначе первый кадр после установки рисует рельсу по курсу 0
        // и мигает при любом другом курсе (при курсе 0, «смотреть прямо», мигания нет)
        if (!anglesInitialized) return this.entityData.get(AIM_YAW)
        return Mth.rotLerp(partialTick, aimYawO, aimYaw)
    }

    /** Дополнительный (сверх базового наклона модели) угол подъёма направляющей с интерполяцией. */
    fun getAimPitch(partialTick: Float): Float {
        if (!anglesInitialized) return this.entityData.get(AIM_PITCH)
        return Mth.lerp(partialTick, aimPitchO, aimPitch)
    }

    /**
     * Смещение угла направляющей (градусы, <= 0) во время раскладывания, только для отрисовки. Как у миномёта, установка
     * появляется с почти горизонтальной направляющей, и она поднимается до рабочего угла синхронно с раскладыванием ножек
     * (ножки в анимации deploy начинают движение в 0,15 с и ложатся к 0,8 с). После раскладывания смещение равно нулю.
     */
    fun getDeployPitchOffset(partialTick: Float): Float {
        val seconds = getDeploySeconds(partialTick)
        if (seconds >= DEPLOY_DURATION / 20f) return 0f
        val t = ((seconds - DEPLOY_RISE_START) / (DEPLOY_RISE_END - DEPLOY_RISE_START)).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return -BASE_ELEVATION * (1f - smooth)
    }

    /**
     * Время раскладывания в секундах: общие часы рельсы и ножек. На клиенте синхронизируемое значение приходит неровно,
     * поэтому тики считаются локально (см. tickDeployClient).
     */
    fun getDeploySeconds(partialTick: Float): Float {
        val ticks = if (this.level().isClientSide && deployTicksClient >= 0) deployTicksClient else this.entityData.get(DEPLOY_TICKS)
        return if (ticks >= DEPLOY_DURATION) DEPLOY_DURATION / 20f else (ticks + partialTick) / 20f
    }

    /** Полный угол возвышения направляющей относительно земли, для HUD. */
    fun getElevation(partialTick: Float): Float = BASE_ELEVATION + getAimPitch(partialTick)

    /** Целевой мировой угол платформы (сервер). */
    fun setTargetYaw(yaw: Float) {
        this.entityData.set(TARGET_YAW, Mth.wrapDegrees(yaw))
    }

    /** Изменить целевой угол подъёма на [delta] градусов с ограничением (сервер). */
    fun adjustPitch(delta: Float) {
        val pitch = (this.entityData.get(TARGET_PITCH) + delta).coerceIn(minExtraPitch(), maxExtraPitch())
        this.entityData.set(TARGET_PITCH, pitch)
    }

    /**
     * Пределы подъёма направляющей берутся из TurretPitchRange в wing_drone_launcher.json, как у миномёта:
     * [минимум, максимум] полного угла возвышения в градусах (turretMinPitch / turretMaxPitch базы).
     * Наш угол [TARGET_PITCH] отсчитывается от наклона модели [BASE_ELEVATION], поэтому вычитаем его.
     */
    fun minExtraPitch(): Float = this.turretMinPitch - BASE_ELEVATION

    fun maxExtraPitch(): Float = this.turretMaxPitch - BASE_ELEVATION

    /** Мировой угол подъёма направляющей с учётом раскладывания (для коллизий). */
    private fun collisionElevation(): Double =
        (getElevation(1f) + getDeployPitchOffset(0f)).toDouble()

    /**
     * Точка модели рельсы (x, y, z в пикселях геометрии rail) в мире: поворот вокруг оси (0, 5, 0) на угол подъёма,
     * затем по курсу платформы. Ось платформы стоит над центром основания ([PIVOT_BACK_PX] = 0), то есть в начале координат сущности.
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

    /**
     * Курс основания с точностью сетевого пакета (256 шагов на оборот). Клиент получает именно такое значение, и если сервер
     * считает коллизию по точному курсу, формы расходятся, а сервер откатывает (выталкивает) игрока.
     */
    private fun baseShapeYaw(): Double = Mth.floor(this.yRot * 256f / 360f + 1.0e-3f) * 360.0 / 256.0

    /** Точка модели основания (пиксели геометрии base) в мире: основание повёрнуто только по курсу сущности. */
    private fun basePoint(px: Double, py: Double, pz: Double): Vec3 {
        val b = Math.toRadians(baseShapeYaw())
        return Vec3(
            this.x + (kotlin.math.sin(b) * pz + kotlin.math.cos(b) * px) / 16.0,
            this.y + py / 16.0,
            this.z + (-kotlin.math.cos(b) * pz + kotlin.math.sin(b) * px) / 16.0
        )
    }

    /** Коробка, охватывающая точки; снизу доходит до земли (y сущности), сверху не ниже [minHeight]. */
    private fun solidBox(points: List<Vec3>, minHeight: Double = MIN_SOLID_HEIGHT): AABB {
        var minX = Double.MAX_VALUE; var minZ = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE; var maxZ = -Double.MAX_VALUE
        for (p in points) {
            minX = minOf(minX, p.x); minZ = minOf(minZ, p.z)
            maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
        }
        return AABB(minX, this.y, minZ, maxX, maxOf(maxY, this.y + minHeight), maxZ)
    }

    /** Мировые коробки твёрдых частей: [0] основание, [1] сошки, далее рельса участками от оси к носу. */
    private fun computePartBoxes(
        aim: Double = getAimYaw(1f).toDouble(),
        elev: Double = collisionElevation(),
        solidHeight: Double = LAUNCHER_SOLID_HEIGHT
    ): List<AABB> {
        val boxes = ArrayList<AABB>(PART_COUNT)

        // Основание: плита 14 x 14 пикселей (x, z от -7 до 7) со стойками высотой 6.6
        val base = ArrayList<Vec3>(8)
        for (bx in doubleArrayOf(-7.0, 7.0)) for (bz in doubleArrayOf(-7.0, 7.0)) for (by in doubleArrayOf(0.0, 6.6))
            base.add(basePoint(bx, by, bz))
        boxes.add(solidBox(base, solidHeight))

        // Сошки: перекладина на рельсе и разведённые ножки до земли
        val bipod = ArrayList<Vec3>(8)
        for (bx in doubleArrayOf(-BIPOD_HALF_W, BIPOD_HALF_W)) for (bz in doubleArrayOf(-29.0, -26.0))
            bipod.add(railPoint(bx, 2.4, bz, aim, elev))
        boxes.add(solidBox(bipod, solidHeight))

        // Рельса: от заднего торца (z = 3.4) до носа (z = -36), по участкам, вместе с килем и упорами
        val step = (RAIL_REAR_Z - RAIL_FRONT_Z) / RAIL_SEGMENTS
        for (i in 0 until RAIL_SEGMENTS) {
            val z0 = RAIL_REAR_Z - step * i
            val z1 = z0 - step
            val pts = ArrayList<Vec3>(8)
            for (bx in doubleArrayOf(-RAIL_HALF_W, RAIL_HALF_W)) for (bz in doubleArrayOf(z0, z1)) for (by in doubleArrayOf(2.4, 6.8))
                pts.add(railPoint(bx, by, bz, aim, elev))
            boxes.add(solidBox(pts, solidHeight))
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
            for (box in computePartBoxes(aim, elev, MIN_SOLID_HEIGHT)) {
                val probe = AABB(
                    box.minX + PLACEMENT_MARGIN, box.minY + PLACEMENT_MARGIN, box.minZ + PLACEMENT_MARGIN,
                    box.maxX - PLACEMENT_MARGIN, box.maxY, box.maxZ - PLACEMENT_MARGIN
                )
                if (this.level().getBlockCollisions(this, probe).iterator().hasNext()) return false
            }
        }
        return true
    }

    override fun getOBBs(): MutableList<OBB> = allObbs

    /** Выталкивание по OBB (из-за него дёргало) не нужно: всё твёрдое идёт обычной коллизией, как блок. */
    override fun supportEntities() {}

    /** Установка не сдвигается ничем: ни толчком других транспортных средств и аппарата, ни опорой, как блок. */
    override fun push(pX: Double, pY: Double, pZ: Double) {}

    /**
     * Любой импульс (взрыв упавшего аппарата, отбрасывание, пакет скорости с сервера) не должен ни сдвигать установку, ни подбрасывать её.
     * Раньше сервер откатывал позицию (holdPosition), а клиент успевал применить скорость взрыва и «улетал», затем возвращался
     * при синхронизации позиции. Теперь фильтр стоит в самом setDeltaMovement, поэтому работает и на клиенте: остаётся только
     * падение вниз (своя гравитация).
     */
    override fun setDeltaMovement(motion: Vec3) {
        // Клиент своей скорости у установки не имеет: позицию ей даёт только сервер (см. move)
        if (this.level().isClientSide) {
            super.setDeltaMovement(Vec3.ZERO)
            return
        }
        super.setDeltaMovement(if (motion.x == 0.0 && motion.z == 0.0 && motion.y <= 0.0) motion else Vec3(0.0, minOf(motion.y, 0.0), 0.0))
    }

    private var anchorSet = false
    private var anchorX = 0.0
    private var anchorY = 0.0
    private var anchorZ = 0.0

    /**
     * Страховка (сервер): положение установки по горизонтали запоминается, и всё, что всё же сдвинуло её (например, взлетающий
     * аппарат на рельсе), откатывается в том же тике, а скорость по горизонтали обнуляется. Перенос больше блока (команда /tp)
     * считается новым положением.
     */
    private fun holdPosition() {
        // Скорость: по горизонтали всегда ноль, вверх тоже ноль (взлететь установка не может), вниз только собственная гравитация
        val v = this.deltaMovement
        if (v.x != 0.0 || v.z != 0.0 || v.y > 0.0) this.deltaMovement = Vec3(0.0, minOf(v.y, 0.0), 0.0)
        if (!anchorSet) {
            anchorSet = true
            anchorX = this.x
            anchorY = this.y
            anchorZ = this.z
            return
        }
        // Падение вниз (убрали блок под ней) принимаем как новое положение: стоять в воздухе она не должна
        if (this.y < anchorY - 1.0E-6) anchorY = this.y
        val dx = this.x - anchorX
        val dy = this.y - anchorY
        val dz = this.z - anchorZ
        val d2 = dx * dx + dz * dz + dy * dy
        if (d2 < 1.0E-6) return
        if (d2 > 2.25) {
            // Перенос больше блока (команда /tp) считается новым положением
            anchorX = this.x
            anchorY = this.y
            anchorZ = this.z
        } else {
            // Любой сдвиг (взлетающий аппарат, другой транспорт, толчок, подъём на блок) откатывается целиком, включая высоту
            this.setPos(anchorX, anchorY, anchorZ)
            // Не рассылать клиенту пакет скорости от толчка (взрыв и т.п.)
            this.hurtMarked = false
        }
    }

    /** Новое законное положение по высоте (подъём из блока в liftOutOfGround): якорь переезжает вместе с ним. */
    private fun reanchorY() {
        anchorY = this.y
    }

    /** OBB по кубу модели. [c] центр в мире, [hx], [hy], [hz] полуразмеры в пикселях модели. */
    private fun modelObb(c: Vec3, hx: Double, hy: Double, hz: Double, rot: Quaterniond) =
        OBB(Vector3d(c.x, c.y, c.z), Vector3d(hx / 16, hy / 16, hz / 16), rot, OBB.Part.BODY)

    /** Пересчёт хитбокса и твёрдой формы, только когда изменились положение, курс, угол, аппарат или земля под ножками. */
    private fun updateModelShapes() {
        val aim = getAimYaw(1f).toDouble()
        val elev = collisionElevation()
        val drone = dronePartsActive()

        // Пятки сошек: стоят на земле под собой, как у модели (см. tickLegGround)
        val attach = railPoint(0.0, 1.9, -27.6, aim, elev)
        val aimCos = kotlin.math.cos(Math.toRadians(aim))
        val aimSin = kotlin.math.sin(Math.toRadians(aim))
        val grounds = DoubleArray(2) { i ->
            val x = if (i == 0) LEG_FOOT_X_PX / 16 else -LEG_FOOT_X_PX / 16
            groundTopAt(attach.x + aimCos * x, attach.z + aimSin * x, this.y + LEG_SEARCH_UP)
        }

        val key = listOf(x, y, z, yRot.toDouble(), aim, elev, grounds[0], grounds[1], if (drone) 1.0 else 0.0)
            .map { Math.round(it * 200.0) }
        if (key == poseKey) return
        poseKey = key

        val obbs = ArrayList<OBB>()
        val baseRot = Quaterniond().rotateY(Math.toRadians(-baseShapeYaw()))
        val yawRot = Quaterniond().rotateY(Math.toRadians(-aim))
        val railRot = Quaterniond(yawRot).rotateX(-Math.toRadians(elev))

        // b: x0, x1, y0, y1, z0, z1 в пикселях модели
        for (b in BASE_CUBES) obbs.add(
            modelObb(basePoint((b[0] + b[1]) / 2, (b[2] + b[3]) / 2, (b[4] + b[5]) / 2),
                (b[1] - b[0]) / 2, (b[3] - b[2]) / 2, (b[5] - b[4]) / 2, Quaterniond(baseRot))
        )
        fun addCube(b: DoubleArray, angle: Double, rot: Quaterniond) = obbs.add(
            modelObb(railPoint((b[0] + b[1]) / 2, (b[2] + b[3]) / 2, (b[4] + b[5]) / 2, aim, angle),
                (b[1] - b[0]) / 2, (b[3] - b[2]) / 2, (b[5] - b[4]) / 2, Quaterniond(rot))
        )
        addCube(PLATFORM_CUBE, 0.0, yawRot)
        for (b in RAIL_CUBES) addCube(b, elev, railRot)

        // Сошки: перекладина всегда горизонтальна, ножки с развалом 16 градусов до земли, плоские пятки
        obbs.add(modelObb(attach, 5.4, 0.5, 0.6, Quaterniond(yawRot)))
        val splay = Math.toRadians(LEG_SPLAY_DEG)
        for ((i, side) in doubleArrayOf(1.0, -1.0).withIndex()) {
            val length = (attach.y - grounds[i]).coerceAtLeast(0.1)
            val topX = side * 3.5 / 16
            val bottomX = topX + side * length * kotlin.math.tan(splay)
            val midX = (topX + bottomX) / 2
            obbs.add(
                modelObb(
                    Vec3(attach.x + aimCos * midX, attach.y - length / 2, attach.z + aimSin * midX),
                    0.5, length * 8 / kotlin.math.cos(splay), 0.6, Quaterniond(yawRot).rotateZ(side * splay)
                )
            )
            obbs.add(
                modelObb(
                    Vec3(attach.x + aimCos * bottomX, grounds[i] + 0.25 / 16, attach.z + aimSin * bottomX),
                    1.5, 0.25, 1.5, Quaterniond(yawRot)
                )
            )
        }

        val droneObbStart = obbs.size
        if (drone) {
            for (b in DRONE_SOLID_BOXES) {
                val mirrors = if (b[0] <= 0.0 && b[1] >= 0.0) doubleArrayOf(1.0) else doubleArrayOf(1.0, -1.0)
                for (m in mirrors) {
                    val xa = b[0] * m
                    val xb = b[1] * m
                    val c = railPoint(
                        DRONE_SCALE * (xa + xb) / 2.0,
                        PIVOT_HEIGHT_PX + DRONE_REL_Y + DRONE_SCALE * (b[2] + b[3]) / 2.0,
                        PIVOT_BACK_PX - DRONE_REL_F + DRONE_SCALE * (b[4] + b[5]) / 2.0,
                        aim, elev
                    )
                    obbs.add(
                        modelObb(
                            c, DRONE_SCALE * abs(xb - xa) / 2.0,
                            maxOf(DRONE_SCALE * (b[3] - b[2]) / 2.0, DRONE_OBB_MIN_HALF_HEIGHT_PX),
                            DRONE_SCALE * (b[5] - b[4]) / 2.0, Quaterniond(railRot)
                        )
                    )
                }
            }
        }
        droneObbs = obbs.drop(droneObbStart)

        // Один ровный блок вокруг всей модели, как у миномёта: плоский верх и плоские бока. Высота меняется с углом,
        // длина и ширина с направлением. Он же хитбокс: то, что видно (F3+B), то и твёрдое, и кликается.
        val box = enclosingBox(obbs)
        val center = box.center
        allObbs = arrayListOf(
            OBB(
                Vector3d(center.x, center.y, center.z),
                Vector3d(box.xsize / 2, box.ysize / 2, box.zsize / 2),
                Quaterniond(), OBB.Part.BODY
            )
        )
        partsBox = box
    }

    /** Стоит ли аппарат на рельсе окончательно: только тогда он твёрдый (во время посадки он ещё «растёт» и опускается). */
    private fun dronePartsActive(): Boolean =
        hasDrone() && this.entityData.get(DRONE_TICKS) >= DRONE_SETTLE_TICKS

    /** Ровная (по осям мира) коробка вокруг всех частей модели; низ не выше основания, высота не меньше [MIN_SOLID_HEIGHT]. */
    private fun enclosingBox(obbs: List<OBB>): AABB {
        var minX = Double.MAX_VALUE; var minY = this.y; var minZ = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = this.y + MIN_SOLID_HEIGHT; var maxZ = -Double.MAX_VALUE
        val p = Vector3d()
        val signs = doubleArrayOf(-1.0, 1.0)
        for (obb in obbs) {
            for (sx in signs) for (sy in signs) for (sz in signs) {
                p.set(obb.extents.x * sx, obb.extents.y * sy, obb.extents.z * sz)
                obb.rotation.transform(p)
                p.add(obb.center.x, obb.center.y, obb.center.z)
                minX = minOf(minX, p.x); minY = minOf(minY, p.y); minZ = minOf(minZ, p.z)
                maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
            }
        }
        return AABB(minX, minY, minZ, maxX, maxY, maxZ)
    }

    /** Коробка вокруг всей твёрдой формы. Нужна для поиска наступивших и стоящих на установке. */
    private var partsBox: AABB = AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)

    private fun refreshLauncherCollisionBox() {
        // Коробка самой сущности только по плите основания: по ней идёт падение и стояние на земле.
        // Хитбокс (попадания, прицел, клик) это OBB по модели, коллизия это коробка сущности (см. конец tick).
        this.boundingBox = AABB(
            this.x - PAD_HALF, this.y, this.z - PAD_HALF,
            this.x + PAD_HALF, this.y + PAD_TOP, this.z + PAD_HALF
        )
        updateModelShapes()
    }

    /**
     * Если на аппарат (его крылья или корпус на рельсе) наступить сверху, он взрывается (сервер).
     * «Наступил» значит: живое существо стоит на земле (в том числе на OBB аппарата), и тонкий слой под его ногами
     * пересекается с OBB аппарата.
     */
    private fun tickStepOnDrone() {
        if (!dronePartsActive()) return
        if (droneObbs.isEmpty()) return
        val candidates = this.level().getEntitiesOfClass(
            net.minecraft.world.entity.LivingEntity::class.java, partsBox.inflate(0.1, 0.4, 0.1)
        ) { it.isAlive && !it.isSpectator && it.onGround() }
        for (entity in candidates) {
            val feet = entity.boundingBox
            // Только тот, кто стоит на верхней грани блока, и именно над аппаратом (крылья или корпус)
            if (abs(feet.minY - partsBox.maxY) > STEP_ON_TOLERANCE) continue
            val probe = AABB(feet.minX, partsBox.minY, feet.minZ, feet.maxX, feet.minY, feet.maxZ)
            if (droneObbs.any { OBB.isColliding(it, probe) }) {
                explodeLauncherOnStepOn()
                return
            }
        }
    }

    /**
     * Наступили на аппарат на рельсе: аппарат взрывается, и сама установка тоже разрушается (звук взрыва, установка исчезает),
     * но предмет установки НЕ выпадает (в отличие от [destroy], где он выпадает целым). Остальное, как в [destroy].
     */
    private fun explodeLauncherOnStepOn() {
        if (destroyed) return
        destroyed = true
        if (isLinked()) unlinkMonitor()
        if (isEngineRunning()) stopEngine(false)
                if (hasDrone()) explodeDroneOnRail()
        val level = this.level()
        if (level is ServerLevel) {
            level.explode(null, this.x, this.y, this.z, 0f, net.minecraft.world.level.Level.ExplosionInteraction.NONE)
        }
        this.discard()
    }

    /** Аппарат на рельсе взрывается на месте (сервер): тот же взрыв и звук, что у сбитого аппарата; установка остаётся без аппарата. */
    private fun explodeDroneOnRail() {
        if (!hasDrone()) return
        // Взрыв собственного аппарата установку не трогает (и взрывная волна, и добивание уже сломанной)
        selfBlastUntil = this.level().gameTime + SELF_BLAST_GRACE_TICKS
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
        // Земля под пусковой не защищается: блоки ломаются взрывом аппарата так же, как и везде (с аппаратом на рельсе или без)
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
            reanchorY()
        }
    }

    override fun tick() {
        if (!this.level().isClientSide) holdPosition()
        refreshLauncherCollisionBox()
        super.tick()

        // Физика (гравитация, падение на землю, остановка на земле) теперь общая, из VehicleEntity.baseTick() + fixedEngine()
        // (EngineType Fixed, как у миномёта). Здесь только защита от проваливания в блок и пересчёт коробок.
        if (this.isRemoved) return
        if (!this.level().isClientSide) liftOutOfGround()
        if (!this.level().isClientSide) holdPosition()
        refreshLauncherCollisionBox()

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
            tickDrone()
            tickStepOnDrone()
            if (this.isRemoved) return
        } else {
            tickDeployClient()
            tickLegGround()
            tickSettleClient()
            WingDroneLauncherClient.tickDriveSounds(this)
            tickPropeller()
            tickExhaust()
        }

        val syncedYaw = this.entityData.get(AIM_YAW)
        val syncedPitch = this.entityData.get(AIM_PITCH)
        if (level.isClientSide) {
            // Пакеты с углами приходят неравномерно (за тик то ноль шагов привода, то два), и платформа шла бы рывками.
            // Клиент догоняет серверный угол с запаздыванием в тик-два; большой скачок (загрузка, телепорт) принимает сразу.
            val diffYaw = Mth.wrapDegrees(syncedYaw - this.aimYaw)
            this.aimYaw = if (abs(diffYaw) > CLIENT_AIM_SNAP || abs(diffYaw) < CLIENT_AIM_EPSILON) syncedYaw
            else Mth.wrapDegrees(this.aimYaw + diffYaw * CLIENT_AIM_FOLLOW)
            val diffPitch = syncedPitch - this.aimPitch
            this.aimPitch = if (abs(diffPitch) > CLIENT_AIM_SNAP || abs(diffPitch) < CLIENT_AIM_EPSILON) syncedPitch
            else this.aimPitch + diffPitch * CLIENT_AIM_FOLLOW
        } else {
            this.aimYaw = syncedYaw
            this.aimPitch = syncedPitch
        }
        refreshLauncherCollisionBox()
        // Итоговая коробка сущности на время между тиками: весь невидимый блок (плоский верх и бока, как у миномёта).
        // Внутри тика (движение, падение, проверки блоков) коробка остаётся плитой основания, её возвращает refreshLauncherCollisionBox().
        this.boundingBox = partsBox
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

    /** Ёмкость бака сервер определяет один раз после загрузки (из MaxEnergy в wing_drone.json) и отдаёт клиенту для HUD. */
    private var capacityKnown = false

    /** Бак аппарата на рельсе, 0..1; -1, если топливо отключено (MaxEnergy = 0) или аппарата нет. Для HUD. */
    fun getFuelFraction(): Float {
        val capacity = this.entityData.get(DRONE_CAPACITY)
        if (!hasDrone() || capacity <= 0) return -1f
        return (this.entityData.get(DRONE_ENERGY).toFloat() / capacity).coerceIn(0f, 1f)
    }

    /** Предмет аппарата с сохранённой энергией в NBT (Energy): при снятии с рельсы заряд не теряется, при установке читается обратно. */
    private fun droneItemStack(): ItemStack {
        val stack = ItemStack(ModItems.WING_DRONE.get())
        if (this.entityData.get(DRONE_CAPACITY) > 0) stack.getOrCreateTag().putInt("Energy", this.entityData.get(DRONE_ENERGY))
        return stack
    }

    /**
     * Открывает инвентарь пусковой (вызывается по Shift+E, см. OpenWingDroneLauncherInventoryMessage).
     * Открывается всегда, есть аппарат на рельсе или нет (батареи можно положить заранее).
     */
    fun openInventory(player: Player) {
        if (player !is ServerPlayer || player.isSpectator) return
        openMenu(player)
    }

    /** Звук заправки аппарата на рельсе (сервер). При зарядке из инвентаря повторяется не чаще раза в [REFUEL_SOUND_COOLDOWN] тиков. */
    private fun playRefuelSound() {
        val level = this.level()
        if (level.isClientSide) return
        val now = level.gameTime
        if (now - lastRefuelSoundTick < REFUEL_SOUND_COOLDOWN) return
        lastRefuelSoundTick = now
        level.playSound(null, this.x, this.y + 1.0, this.z, ModSounds.WING_DRONE_REFUEL.get(), SoundSource.NEUTRAL, 1f, 1f)
    }

    /**
     * Топливо из инвентаря: как у A-10 (VehicleEntity) пусковая вытягивает энергию из предметов с энергией (батарея, батарейный блок)
     * в бак аппарата: extractEnergy на min(запас, нехватка). Проверка раз в 20 тиков и сразу после изменения инвентаря.
     */
    private fun tickInventoryCharge() {
        if (!chargeCheckDirty && this.tickCount % INVENTORY_CHARGE_PERIOD != 0) return
        chargeCheckDirty = false
        val capacity = this.entityData.get(DRONE_CAPACITY)
        if (!hasDrone() || capacity <= 0) return
        for (i in 0 until getContainerSize()) {
            val needed = capacity - this.entityData.get(DRONE_ENERGY)
            if (needed <= 0) break
            val stack = this.getItem(i)
            if (stack.isEmpty) continue
            val storage = stack.getCapability(ForgeCapabilities.ENERGY).resolve().orElse(null) ?: continue
            if (storage.energyStored <= 0) continue
            val extracted = storage.extractEnergy(minOf(storage.energyStored, needed), false)
            if (extracted > 0) {
                this.entityData.set(DRONE_ENERGY, this.entityData.get(DRONE_ENERGY) + extracted)
                playRefuelSound()
                // Заряд предмета хранится в его NBT: сообщаем контейнеру, чтобы открытое окно обновилось
                this.setChanged()
            }
        }
    }

    private fun tickDrone() {
        if (!this.level().isClientSide && !capacityKnown) {
            capacityKnown = true
            this.entityData.set(DRONE_CAPACITY, WingDroneEntity.tankCapacity(this.level()))
        }
        if (!hasDrone()) {
            // Аппарата нет, двигатель работать не может
            if (isEngineRunning()) stopEngine(false)
            setRailPower(0.0)
            resetEngineTemp()
            return
        }
        val ticks = this.entityData.get(DRONE_TICKS)
        if (ticks < DRONE_SETTLE_TICKS) this.entityData.set(DRONE_TICKS, ticks + 1)
        tickInventoryCharge()
        tickEngineTemp()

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
            launchRequestUntil = 0L
            launchPressPending = false
            // Состояние прежнего аппарата (заглох без топлива, пауза после отказа взлёта, подсказки) новому не передаётся
            engineDiedNoEnergy = false
            launchRetryTick = 0L
            noEnergyHintTick = 0L
            setRailPower(0.0)
            return
        }
        val controller = EntityFindUtil.findPlayer(level, getController())
        val active = controller != null && canBeControlledBy(controller)
        if (!active) {
            launchRequestUntil = 0L
            launchPressPending = false
            // Оператор не в мониторе: ввод не принимается, мощность сама плавно падает до нуля (винт замедляется, звук затихает),
            // на нуле двигатель глохнет
            railThrottleInput = 0
            if (railPowerExact > 0.0) {
                setRailPower(railPowerExact - RAIL_POWER_IDLE_DECAY)
                if (railPowerExact <= 0.0 && isEngineRunning()) stopEngine(true)
            }
            // Без энергии двигатель глохнет и без оператора
            if (isTankEmpty() && isEngineRunning() && getEngineTicks() >= NO_ENERGY_STALL_TICKS) {
                engineDiedNoEnergy = true
                stopEngine(true)
            }
            return
        }
        if (level.gameTime - railInputTime > 5L) railThrottleInput = 0
        val up = (railThrottleInput and 16) != 0
        val down = (railThrottleInput and 32) != 0

        // Двигатель заглох без топлива: рычаг не держится, мощность сама сходит к нулю, даже если оператор в мониторе и жмёт Ctrl.
        // Заводить двигатель с пустым баком можно (он покашляет и заглохнет), выше NO_ENERGY_POWER_CAP мощность не поднимается.
        if (engineDiedNoEnergy) {
            if (up && level.gameTime >= noEnergyHintTick) {
                noEnergyHintTick = level.gameTime + 60L
                controller!!.displayClientMessage(
                    Component.translatable("tips.superbwarfare.wing_drone_launcher.no_energy").withStyle(ChatFormatting.RED), true
                )
            }
            if (railPowerExact > 0.0) setRailPower(railPowerExact - RAIL_POWER_IDLE_DECAY)
        } else if (up != down) {
            setRailPower(railPowerExact + if (up) RAIL_POWER_STEP else -RAIL_POWER_STEP)
        }

        // Пустой бак (нет батареи или она села): мощность не выше 5%, двигатель покашляет и глохнет
        val noEnergy = isTankEmpty()
        if (noEnergy) {
            if (railPowerExact > NO_ENERGY_POWER_CAP) setRailPower(NO_ENERGY_POWER_CAP)
            if (up && railPowerExact >= NO_ENERGY_POWER_CAP && level.gameTime >= noEnergyHintTick) {
                noEnergyHintTick = level.gameTime + 60L
                controller!!.displayClientMessage(
                    Component.translatable("tips.superbwarfare.wing_drone_launcher.no_energy").withStyle(ChatFormatting.RED), true
                )
            }
        } else {
            engineDiedNoEnergy = false
        }
        if (railPowerExact <= 0.0 && !up) engineDiedNoEnergy = false

        // Двигатель заводится сам, когда есть мощность, и глохнет на нуле
        if (railPowerExact > 0.0 && !isEngineRunning() && !engineDiedNoEnergy) startEngine()
        else if (railPowerExact <= 0.0 && isEngineRunning()) stopEngine(true)
        else if (noEnergy && isEngineRunning() && getEngineTicks() >= NO_ENERGY_STALL_TICKS) {
            // Без энергии двигатель не держится: звук остановки, винт выбегает по инерции. Завести снова можно, только вернув рычаг на 0
            engineDiedNoEnergy = true
            stopEngine(true)
        }

        // Пробел: нажатие запоминается, пока не выполнятся все условия взлёта (раскрутка, посадка аппарата), и игрок видит, чего не хватает
        val launchKey = (railThrottleInput and 64) != 0
        if (launchPressPending) {
            launchPressPending = false
            launchRequestUntil = level.gameTime + LAUNCH_REQUEST_TICKS
            when {
                !isEngineRunning() || railPowerExact < TAKEOFF_POWER -> {
                    launchRequestUntil = 0L
                    controller!!.displayClientMessage(
                        Component.translatable("tips.superbwarfare.wing_drone_launcher.need_power", TAKEOFF_POWER)
                            .withStyle(ChatFormatting.YELLOW), true
                    )
                }
                getEngineTicks() < ENGINE_SPINUP_TICKS -> controller!!.displayClientMessage(
                    Component.translatable("tips.superbwarfare.wing_drone_launcher.engine_spooling")
                        .withStyle(ChatFormatting.YELLOW), true
                )
            }
        }
        val wantsLaunch = launchKey || level.gameTime <= launchRequestUntil
        if (wantsLaunch && railPowerExact >= TAKEOFF_POWER && getEngineTicks() >= ENGINE_SPINUP_TICKS && getDroneSettle(1f) >= 1f &&
            level.gameTime >= launchRetryTick
        ) {
            launchRequestUntil = 0L
            launchWingDrone(controller!!)
            // Если взлёт не состоялся (путь закрыт, нет энергии), следующая попытка не раньше чем через 2 с
            if (hasDrone()) {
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
     * Вызывается по пробелу, когда мощность не ниже [TAKEOFF_POWER] (см. tickRailPower).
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

        // Без энергии аппарат не взлетает (как A-10 без энергии не тянет): сначала зарядить кликом по пусковой батареей
        val tankCapacity = this.entityData.get(DRONE_CAPACITY)
        val tankEnergy = this.entityData.get(DRONE_ENERGY)
        if (tankCapacity > 0 && tankEnergy <= 0) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_launcher.no_energy").withStyle(ChatFormatting.RED), true
            )
            return
        }
        val level = this.level()
        val yaw = getAimYaw(1f)
        val elevation = getElevation(1f)
        val direction = net.minecraft.world.phys.Vec3.directionFromRotation(-elevation, yaw).normalize()
        // Аппарат появляется ровно там, где его рисует рендерер на направляющей, и дальше разгоняется по рельсе
        val startPos = railStartPosition(yaw, elevation)
        if (!isLaunchPathClear(startPos, direction)) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.wing_drone_launcher.launch_blocked")
                    .withStyle(ChatFormatting.RED), true
            )
            return
        }
        val wingDrone = ModEntities.WING_DRONE.get().create(level) ?: return
        wingDrone.moveTo(startPos.x, startPos.y, startPos.z, yaw, -elevation)
        wingDrone.prepareForLaunch(yaw, elevation, getRailPower(), if (tankCapacity > 0) tankEnergy else Int.MAX_VALUE, launcherTemp)
        if (!level.addFreshEntity(wingDrone)) return
        this.entityData.set(DRONE_ENERGY, 0)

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
        // Звука старта при отрыве нет: он был слишком мультяшным
    }

    /**
     * Где в мире стоит «Wing Drone» на направляющей (начало разгона). Повторяет геометрию рендерера:
     * платформа вращается вокруг точки (0, 5, 0) модели (над началом координат сущности, в центре основания),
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
        // Ось платформы: над началом координат основания (PIVOT_BACK_PX = 0)
        val pivotX = this.x + kotlin.math.sin(baseYaw) * (PIVOT_BACK_PX / 16.0)
        val pivotZ = this.z - kotlin.math.cos(baseYaw) * (PIVOT_BACK_PX / 16.0)
        val pivotY = this.y + PIVOT_HEIGHT_PX / 16.0
        return net.minecraft.world.phys.Vec3(
            pivotX - kotlin.math.sin(aim) * (forwardPx / 16.0),
            pivotY + upPx / 16.0,
            pivotZ + kotlin.math.cos(aim) * (forwardPx / 16.0)
        )
    }

    /**
     * Свободен ли путь запуска: коридор длиной [LAUNCH_LENGTH_BLOCKS] блока (3: блок прямо перед пусковой и ещё 2 за ним) от точки старта вдоль рельсы и шириной в один блок:
     * только центральная линия, боковые блоки ([LAUNCH_SIDE_BLOCKS] = 0) не проверяются. Высота ячейки равна высоте хитбокса аппарата.
     * Проверяются только блоки (листва по конфигу не мешает); сущности (оператор, части самой пусковой) не учитываются,
     * иначе твёрдый корпус пусковой блокировал бы собственный запуск. Длина разбега по мощности больше не проверяется.
     */
    private fun isLaunchPathClear(start: net.minecraft.world.phys.Vec3, direction: net.minecraft.world.phys.Vec3): Boolean {
        val height = LAUNCH_CELL_HEIGHT
        // Горизонтальный вектор «вправо» от направления разбега (при почти вертикальном стволе берём его от курса платформы)
        var side = net.minecraft.world.phys.Vec3(-direction.z, 0.0, direction.x)
        if (side.lengthSqr() < 1.0e-6) {
            val aim = Math.toRadians(getAimYaw(1f).toDouble())
            side = net.minecraft.world.phys.Vec3(kotlin.math.cos(aim), 0.0, kotlin.math.sin(aim))
        }
        side = side.normalize()
        val half = LAUNCH_CELL_HALF
        for (i in 0 until LAUNCH_LENGTH_BLOCKS) {
            val center = start.add(direction.scale(i + 0.5))
            for (k in -LAUNCH_SIDE_BLOCKS..LAUNCH_SIDE_BLOCKS) {
                val p = center.add(side.scale(k.toDouble()))
                val box = net.minecraft.world.phys.AABB(
                    p.x - half, p.y, p.z - half,
                    p.x + half, p.y + height, p.z + half
                )
                if (!WingDroneEntity.isVolumeFreeOfBlocks(this.level(), this, box)) return false
            }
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
        // Энергия из предмета (NBT Energy, если аппарат снимали с заряженной рельсы); иначе пустой бак или полный по конфигу
        val capacity = WingDroneEntity.tankCapacity(level)
        capacityKnown = true
        this.entityData.set(DRONE_CAPACITY, capacity)
        val saved = stack.tag?.takeIf { it.contains("Energy") }?.getInt("Energy")
        this.entityData.set(
            DRONE_ENERGY,
            (saved ?: if (WingDroneConfig.START_FULL.get()) capacity else 0).coerceIn(0, capacity)
        )
        if (!player.abilities.instabuild) stack.shrink(1)
        this.entityData.set(DRONE_TICKS, 0)
        this.entityData.set(HAS_DRONE, true)
        resetEngineTemp()
        this.triggerAnim("drone", "place_drone")
    }

    /**
     * Можно ли сейчас поставить аппарат: пусковая развёрнута, рельса пуста, нет замка (с замком нужен ключ, как в interact).
     */
    fun canAcceptDrone(): Boolean = !this.isRemoved && isDeployed() && !hasDrone() && !this.locked

    /**
     * Коробка установки: весь хитбокс пусковой (коробка всех частей и сама коробка сущности вместе) с запасом [INSTALL_MARGIN]
     * со всех сторон. Клик по любой точке этой коробки ставит аппарат.
     */
    fun installBox(): AABB {
        val body = this.boundingBox
        val box = if (partsBox.xsize > 0.0) partsBox.minmax(body) else body
        return box.inflate(INSTALL_MARGIN)
    }

    /**
     * Расстояние от луча взгляда игрока до всей коробки установки (с запасом [INSTALL_MARGIN]) или -1, если луч мимо.
     * Коробка охватывает основание, рельсу и сошки целиком, так что аппарат можно ставить кликом по любой точке установки,
     * а не только по узкому месту, куда попадает обычный прицел сущности.
     */
    fun installRayDistance(eye: Vec3, look: Vec3, reach: Double): Double {
        val box = installBox()
        if (box.contains(eye)) return 0.0
        val hit = box.clip(eye, eye.add(look.scale(reach))).orElse(null) ?: return -1.0
        return hit.distanceTo(eye)
    }

    /** Кратчайшее расстояние от точки [eye] до коробки установки (с запасом [INSTALL_MARGIN]); 0, если точка внутри. */
    fun distanceToInstallBox(eye: Vec3): Double {
        val box = installBox()
        val dx = maxOf(box.minX - eye.x, 0.0, eye.x - box.maxX)
        val dy = maxOf(box.minY - eye.y, 0.0, eye.y - box.maxY)
        val dz = maxOf(box.minZ - eye.z, 0.0, eye.z - box.maxZ)
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    /**
     * Достаёт ли игрок до установки, чтобы поставить аппарат: от глаз до коробки не дальше [INSTALL_MAX_DISTANCE]
     * (плюс [INSTALL_SERVER_TOLERANCE] на рассинхрон клиента и сервера). Проверяется на любом пути установки.
     */
    fun isInInstallRange(player: Player, tolerance: Double = 0.0): Boolean =
        distanceToInstallBox(player.eyePosition) <= INSTALL_MAX_DISTANCE + tolerance

    /** Ставит аппарат из стопки [stack] на рельсу (сервер). Возвращает true, если установлен. */
    fun tryInstallDrone(player: Player, stack: ItemStack): Boolean {
        if (this.level().isClientSide || !canAcceptDrone() || !stack.`is`(ModItems.WING_DRONE.get())) return false
        if (!isInInstallRange(player, INSTALL_SERVER_TOLERANCE)) {
            if (INSTALL_DEBUG) installFailReason(player)?.let { player.displayClientMessage(Component.literal(it), true) }
            return false
        }
        installDrone(player, stack)
        return true
    }

    private fun removeDrone(player: Player) {
        val level = this.level()
        if (isEngineRunning()) stopEngine(true)
        unlinkMonitor()
        val item = droneItemStack()
        this.entityData.set(HAS_DRONE, false)
        this.entityData.set(DRONE_TICKS, 0)
        this.entityData.set(DRONE_ENERGY, 0)
        level.playSound(
            null, this.x, this.y, this.z,
            ModSounds.WING_DRONE_LAUNCHER_RELEASE.get(), SoundSource.NEUTRAL, 1f, 1f
        )
        ItemHandlerHelper.giveItemToPlayer(player, item)
    }

    /** Если установку уничтожили или убрали командой, аппарат не пропадает, а выпадает предметом. */
    override fun remove(reason: RemovalReason) {
        if (!this.level().isClientSide && reason.shouldDestroy()) unlinkMonitor()
        if (!this.level().isClientSide && reason.shouldDestroy()) {
            // Содержимое инвентаря выпадает при уничтожении установки
            for (i in 0 until this.inventory.slots) {
                val stack = this.inventory.getStackInSlot(i)
                if (!stack.isEmpty) this.spawnAtLocation(stack)
            }
            this.clearContent()
        }
        if (!this.level().isClientSide && reason.shouldDestroy() && hasDrone()) {
            val item = droneItemStack()
            this.entityData.set(HAS_DRONE, false)
            this.spawnAtLocation(item)
        }
        super.remove(reason)
    }

    // Клиент: насколько ниже (в пикселях модели) уровня сущности земля под пяткой каждой ножки; ножки на краю блока или над ямой
    // удлиняются до настоящей земли, а не висят в воздухе. Положительное значение: земля ниже; отрицательное: выше (ступенька).
    private var legDropRight = 0.0
    private var legDropLeft = 0.0
    private var legDropInitialized = false

    /** Удлинение ножки в пикселях модели для отрисовки (см. WingDroneLauncherModel). */
    fun getLegDropPx(right: Boolean): Float = (if (right) legDropRight else legDropLeft).toFloat()

    /** Высота верха земли (Y мира) под точкой (x, z): ищем вниз от [fromY] не глубже [LEG_MAX_DROP] блоков. */
    private fun groundTopAt(x: Double, z: Double, fromY: Double): Double {
        val box = AABB(x - 0.08, fromY - LEG_MAX_DROP, z - 0.08, x + 0.08, fromY, z + 0.08)
        var top = fromY - LEG_MAX_DROP
        for (shape in this.level().getBlockCollisions(this, box)) {
            for (b in shape.toAabbs()) {
                if (b.intersects(box)) top = maxOf(top, minOf(b.maxY, fromY))
            }
        }
        return top
    }

    /**
     * Земля под пятками ножек (только клиент, раз в тик). Пятки стоят по сторонам перекладины сошек на [LEG_FOOT_X_PX] пикселей
     * от оси рельсы; точка берётся по курсу платформы, а не по наклону (ножки всегда вертикальны). Значение плавно догоняет цель,
     * чтобы ножка не дёргалась на границе блоков при повороте платформы.
     */
    private fun tickLegGround() {
        val aim = getAimYaw(1f).toDouble()
        val elev = collisionElevation()
        val fromY = this.y + LEG_SEARCH_UP
        val right = railPoint(LEG_FOOT_X_PX, 1.9, -27.6, aim, elev)
        val left = railPoint(-LEG_FOOT_X_PX, 1.9, -27.6, aim, elev)
        val dropR = (this.y - groundTopAt(right.x, right.z, fromY)) * 16.0
        val dropL = (this.y - groundTopAt(left.x, left.z, fromY)) * 16.0
        if (!legDropInitialized) {
            legDropRight = dropR
            legDropLeft = dropL
            legDropInitialized = true
        } else {
            legDropRight += (dropR - legDropRight) * LEG_FOLLOW
            legDropLeft += (dropL - legDropLeft) * LEG_FOLLOW
        }
    }

    /** Локальный счётчик раскладывания клиента: растёт на 1 каждый тик, к серверному значению подтягивается только при большом расхождении. */
    private var deployTicksClient = -1

    private fun tickDeployClient() {
        val synced = this.entityData.get(DEPLOY_TICKS)
        deployTicksClient = if (deployTicksClient < 0 || synced >= DEPLOY_DURATION || kotlin.math.abs(deployTicksClient - synced) > 5) {
            synced
        } else {
            minOf(deployTicksClient + 1, DEPLOY_DURATION)
        }
    }

    private fun tickDeploy() {
        val ticks = this.entityData.get(DEPLOY_TICKS)
        if (ticks >= DEPLOY_DURATION) return
        this.entityData.set(DEPLOY_TICKS, ticks + 1)
    }

    /** Текущая скорость приводов (градусов за тик), только сервер. */
    private var yawVelocity = 0f
    private var aimPitchVelocity = 0f

    /**
     * Скорость привода к цели: желаемая скорость пропорциональна оставшемуся углу (но не выше [maxSpeed]),
     * а сама скорость меняется не быстрее [AIM_ACCELERATION] за тик. Нет скачка скорости на старте и резкого останова.
     */
    private fun approachVelocity(current: Float, diff: Float, maxSpeed: Float): Float {
        val desired = (AIM_GAIN * diff).coerceIn(-maxSpeed, maxSpeed)
        return current + (desired - current).coerceIn(-AIM_ACCELERATION, AIM_ACCELERATION)
    }

    /** Плавно приближает текущие углы к целевым; флаги движения нужны клиенту для звука приводов. */
    private fun tickAim() {
        // Поворот платформы
        var yaw = this.entityData.get(AIM_YAW)
        val diffYaw = Mth.wrapDegrees(this.entityData.get(TARGET_YAW) - yaw)
        val movingYaw = abs(diffYaw) > ANGLE_EPSILON
        // Скорость привода плавно разгоняется и тормозит (ограничено ускорение), поэтому платформа не стартует рывком
        yawVelocity = approachVelocity(yawVelocity, diffYaw, MAX_YAW_SPEED)
        yaw = if (movingYaw || abs(yawVelocity) > VELOCITY_EPSILON) {
            if (abs(diffYaw) <= ANGLE_EPSILON && abs(yawVelocity) <= VELOCITY_EPSILON) { yawVelocity = 0f; yaw + diffYaw }
            else yaw + yawVelocity
        } else {
            yawVelocity = 0f
            yaw + diffYaw
        }
        if (yaw != this.entityData.get(AIM_YAW)) this.entityData.set(AIM_YAW, Mth.wrapDegrees(yaw))
        val yawActive = movingYaw || abs(yawVelocity) > VELOCITY_EPSILON
        if (yawActive != isMovingYaw()) this.entityData.set(MOVING_YAW, yawActive)

        // Подъём направляющей
        var pitch = this.entityData.get(AIM_PITCH)
        val targetPitch = this.entityData.get(TARGET_PITCH).coerceIn(minExtraPitch(), maxExtraPitch())
        val diffPitch = targetPitch - pitch
        val movingPitch = abs(diffPitch) > ANGLE_EPSILON
        aimPitchVelocity = approachVelocity(aimPitchVelocity, diffPitch, MAX_PITCH_SPEED)
        pitch = if (movingPitch || abs(aimPitchVelocity) > VELOCITY_EPSILON) {
            if (abs(diffPitch) <= ANGLE_EPSILON && abs(aimPitchVelocity) <= VELOCITY_EPSILON) { aimPitchVelocity = 0f; pitch + diffPitch }
            else pitch + aimPitchVelocity
        } else {
            aimPitchVelocity = 0f
            pitch + diffPitch
        }
        if (pitch != this.entityData.get(AIM_PITCH)) this.entityData.set(AIM_PITCH, pitch)
        val pitchActive = movingPitch || abs(aimPitchVelocity) > VELOCITY_EPSILON
        if (pitchActive != isMovingPitch()) this.entityData.set(MOVING_PITCH, pitchActive)

    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        // Общая часть взаимодействия с транспортом (как у миномёта): замок и ключ, лом (onCrowbarInteract), IVehicleInteract, бирка.
        suppressMenu = true
        val baseResult = try {
            super.interact(player, hand)
        } finally {
            suppressMenu = false
        }
        if (baseResult != InteractionResult.PASS) return baseResult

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
            if (!isInInstallRange(player, if (level.isClientSide) 0.0 else INSTALL_SERVER_TOLERANCE)) return InteractionResult.PASS
            if (!level.isClientSide) installDrone(player, stack)
            return InteractionResult.sidedSuccess(level.isClientSide)
        }

        // Заправка только через инвентарь пусковой (Shift+E): ПКМ предметом с энергией по пусковой аппарат не заряжает

        if (!player.isShiftKeyDown) return InteractionResult.PASS

        // Лом в основной руке обработала база (onCrowbarInteract); здесь только лом в другой руке
        if (stack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            return onCrowbarInteract(stack, player, hand) ?: InteractionResult.PASS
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

    /**
     * Shift + ПКМ ломом (вызывает общий VehicleEntity.interact): сначала снимаем аппарат, и только потом забираем саму установку
     * (предметы из [getRetrieveItems]). Без Shift лом ничего не делает.
     */
    override fun onCrowbarInteract(stack: ItemStack, player: Player, hand: InteractionHand): InteractionResult? {
        if (!player.isShiftKeyDown) return null
        val level = this.level()
        if (hasDrone()) {
            if (!level.isClientSide) removeDrone(player)
            return InteractionResult.sidedSuccess(level.isClientSide)
        }
        if (!level.isClientSide) {
            level.playSound(
                null, this.x, this.y, this.z,
                ModSounds.WING_DRONE_LAUNCHER_FOLD.get(), SoundSource.NEUTRAL, 1f, 1f
            )
            for (item in getRetrieveItems()) ItemHandlerHelper.giveItemToPlayer(player, item)
            this.discard()
        }
        return InteractionResult.sidedSuccess(level.isClientSide)
    }

    /** Что возвращается игроку при разборе установки (аппарат на рельсе и инвентарь выпадают в remove()). */
    override fun getRetrieveItems(): List<ItemStack> = listOf(ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get()))

    // Максимальное здоровье, как у миномёта, берётся из MaxHealth в data/superbwarfare/sbw/vehicles/wing_drone_launcher.json (40, как у mortar.json).

    /** Установка не лечится сама (в отличие от обычного транспорта): регенерация базового класса отключена. */
    override fun repairAmount(): Float = 0f

    /**
     * Движение идёт через общую физику транспорта (гравитация и fixedEngine из VehicleEntity), но коробка сущности у установки
     * составная (union твёрдых частей) и стоит ниже позиции, поэтому на время движения подставляем обычный AABB сущности:
     * иначе установка утапливалась бы в землю. Коробку частей возвращаем сразу после движения.
     * Удары об землю и стены (общая логика столкновений транспорта: урон, отскок, звук) установке не нужны, как и раньше.
     */
    override fun move(movementType: MoverType, movement: Vec3) {
        // Поршни, шалкеры и любые внешние перемещения установку не двигают, как миномёт; своё движение (гравитация) идёт как SELF
        if (movementType != MoverType.SELF) return
        // Клиент установку не двигает. Общая физика транспорта (гравитация + move) идёт и на клиенте, и если под установкой на клиенте
        // нет чанка (центр чанков ушёл на аппарат, чанки досылаются заново, аппарат только что запущен), она проваливалась под землю
        // вместе с хитбоксом, а потом возвращалась по пакету позиции с сервера. Настоящее падение (убрали блок) приходит пакетами позиции.
        if (this.level().isClientSide) return
        this.boundingBox = this.getDimensions(this.pose).makeBoundingBox(this.x, this.y, this.z)
        this.collisionCoolDown = 2
        super.move(movementType, movement)
        refreshLauncherCollisionBox()
    }

    /**
     * Как у миномёта (MortarEntity.travel): наведение платформы и рельсы идёт в travel(), который вызывает VehicleEntity.baseTick().
     * Сначала общая часть (fixedEngine: стоим на месте, на земле скорость обнуляется), затем привод наведения (только сервер).
     */
    override fun travel() {
        super.travel()
        if (!this.level().isClientSide && isDeployed()) tickAim()
    }

    override fun crushEntities() {}

    /**
     * Установка неподвижна. Без этого взлетающий аппарат, пересекаясь с ней на рельсе, толкал её вбок:
     * общая логика транспорта (preventStacking, supportEntities) добавляет скорость через pushNew, и move() сдвигает сущность.
     */
    override fun pushNew(pX: Double, pY: Double, pZ: Double) {}
    override fun preventStacking() {}

    /**
     * Любой урон (в том числе удары руками и ломом) отнимает здоровье (MaxHealth в wing_drone_launcher.json, как у миномёта); когда оно кончается,
     * установка ломается как миномёт (см. [destroy]): звук взрыва, предмет установки выпадает, а аппарат на направляющей взрывается.
     * Бережно разобрать установку (предмет сразу в инвентарь, аппарат тоже) можно только ломом по Shift + ПКМ.
     *
     * Возвращает то же, что и у миномёта (результат vanilla Entity.hurt, то есть false): если вернуть true, ванильная атака игрока
     * считает удар «успешным по существу» и показывает эффекты крита, взмаха и отбрасывания, а звук удара меняется.
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (this.level().isClientSide || this.isRemoved || destroyed) return false
        if (isInvulnerableTo(source)) return false
        if (this.level().gameTime < selfBlastUntil &&
            (source.`is`(ModDamageTypes.CUSTOM_EXPLOSION) || source.`is`(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION))
        ) return false
        // Удар об землю при падении (общая логика столкновений транспорта) установку не ломает, как и раньше
        if (source.`is`(ModDamageTypes.VEHICLE_STRIKE)) return false
        if (amount <= 0f) return false
        // Урон считает общая система транспорта: иммунитеты (VEHICLE_IMMUNE), защита от своих, модификаторы урона,
        // индикатор попадания и вычитание здоровья. Когда здоровье кончается, VehicleEntity.baseTick() вызывает destroy().
        // Без своих звуков и частиц при ударах: как у миномёта, только общий индикатор попадания базы
        lastHitDroneBlast = source.`is`(ModDamageTypes.CUSTOM_EXPLOSION) &&
                (source.directEntity is WingDroneEntity || source.directEntity is WingDroneLauncherEntity)
        return super.hurt(source, amount)
    }

    /**
     * Здоровье кончилось (например, сломали руками): установка разрушена, как миномёт. Вызывается общей системой транспорта
     * (VehicleEntity.baseTick, один раз), поэтому остова и обломков нет. Сначала звук взрыва, затем предмет установки выпадает целым (с задержкой подбора), как у миномёта; кроме случая, когда её разрушил взрыв аппарата Wing Drone (см. [lastHitDroneBlast]).
     * Аппарат на направляющей при этом взрывается, как любой сбитый аппарат; взрыв происходит до выпадения предмета, чтобы
     * не уничтожить его. Бережно разобрать установку (аппарат возвращается предметом) можно только ломом.
     */
    override fun destroy() {
        if (destroyed) return
        destroyed = true
        if (isLinked()) unlinkMonitor()
        if (isEngineRunning()) stopEngine(false)
        if (hasDrone()) explodeDroneOnRail()
        // Как у миномёта (MortarEntity.destroy): сначала звук взрыва (без урона и разрушений), затем предмет выпадает над установкой
        val level = this.level()
        if (level is ServerLevel) {
            level.explode(null, this.x, this.y, this.z, 0f, net.minecraft.world.level.Level.ExplosionInteraction.NONE)
            // Разрушена взрывом аппарата Wing Drone: предмет установки не выпадает (с аппаратом на рельсе или без него)
            if (!lastHitDroneBlast) {
                val drop = net.minecraft.world.entity.item.ItemEntity(
                    level, this.x, this.y + 1.0, this.z, ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get())
                )
                drop.setPickUpDelay(10)
                level.addFreshEntity(drop)
            }
        }
        this.discard()
    }

    override fun getPickResult(): ItemStack? {
        return ItemStack(ModItems.WING_DRONE_LAUNCHER_DEPLOYER.get())
    }

    companion object {
        /**
         * Положение начала координат модели аппарата на рельсе относительно оси направляющей, пиксели модели (до наклона):
         * вперёд 22.4 (DRONE_Z -22.4 при оси z = 0), по высоте -1.0 (DRONE_Y -0.8 плюс сдвиг масштаба 0.6 вокруг y = 12, минус ось y = 5).
         * Формулы: DRONE_REL_F = PIVOT_BACK_PX - DRONE_Z, DRONE_REL_Y = DRONE_Y + 12 * (1 - 0.6) - 5 (см. WingDroneLauncherRenderer).
         */
        private const val DRONE_REL_F = 22.4
        private const val DRONE_REL_Y = -1.0
        /** Насколько ось платформы (z кости rotating_platform / rail в geo) смещена от начала координат сущности назад. Новая модель центрирована: 0. */
        private const val PIVOT_BACK_PX = 0.0
        private const val PIVOT_HEIGHT_PX = 5.0

        // Геометрия коллизий (пиксели wing_drone_launcher.geo.json)
        private const val RAIL_REAR_Z = 3.4
        private const val RAIL_FRONT_Z = -36.0
        private const val RAIL_HALF_W = 5.4
        private const val BIPOD_HALF_W = 7.7
        private const val RAIL_SEGMENTS = 16
        /** Ножки: поиск земли от этой высоты над сущностью вниз на LEG_MAX_DROP блоков; пятка по бокам от оси, пикселей; плавность. */
        private const val LEG_SEARCH_UP = 0.5
        private const val LEG_MAX_DROP = 3.0
        private const val LEG_FOOT_X_PX = 6.0
        private const val LEG_FOLLOW = 0.35
        /** Коробка сущности по плите основания: полуширина 7 пикселей, высота 3.2 пикселя. */
        private const val PAD_HALF = 7.0 / 16
        private const val PAD_TOP = 3.2 / 16

        private const val LEG_SPLAY_DEG = 16.0

        // Кубы модели wing_drone_launcher.geo.json: x0, x1, y0, y1, z0, z1 (мелкие соседние объединены)
        private val BASE_CUBES = arrayOf(
            doubleArrayOf(-7.0, 7.0, 0.0, 1.4, -7.0, 7.0),
            doubleArrayOf(-5.6, 5.6, 1.4, 3.2, -5.6, 5.6)
        )
        private val PLATFORM_CUBE = doubleArrayOf(-6.1, 6.1, 2.8, 6.6, -1.7, 1.3)
        /** Система рельсы до наклона (поворот вокруг оси y = 5). */
        private val RAIL_CUBES = arrayOf(
            doubleArrayOf(-4.7, 4.7, 4.6, 6.8, -36.0, 2.0), // направляющая с бортами
            doubleArrayOf(-3.7, 3.7, 4.0, 7.6, 0.8, 3.4),   // задний упор
            doubleArrayOf(-2.3, 2.3, 1.5, 5.0, -25.0, -8.0), // киль
            doubleArrayOf(-3.9, 3.9, 2.4, 5.0, -34.0, -25.0), // передний узел
            doubleArrayOf(-3.9, 3.9, 3.4, 4.6, -22.0, -20.4),
            doubleArrayOf(-3.9, 3.9, 3.4, 4.6, -11.0, -9.4),
            doubleArrayOf(-2.6, 2.6, 5.6, 9.6, -24.9, -22.5), // ложементы аппарата
            doubleArrayOf(-2.4, 2.4, 5.6, 9.6, -16.2, -14.2)
        )

        /**
         * Установка по результату прицеливания: сама сущность или любая её твёрдая часть. Прицел мода не отбрасывает части
         * (они не OBB-сущности и ловятся обычной коробкой), поэтому без этого наведение на плиту иногда давало часть, а не установку.
         */
        @JvmStatic
        fun fromTrace(entity: Entity?): WingDroneLauncherEntity? = when (entity) {
            is WingDroneLauncherEntity -> entity
            else -> null
        }

        /**
         * Запас коробки для установки аппарата по взгляду, блоков со всех сторон. Коробка точно по модели давала «мёртвые» места
         * у кромок рельсы, сошек и основания (луч скользил мимо на долю блока, клиент и сервер расходились на границе).
         */
        private const val INSTALL_MARGIN = 0.0

        /** Не используется: дальность установки ограничена [INSTALL_MAX_DISTANCE]. */
        private const val INSTALL_EXTRA_REACH = 0.0

        /** Максимальное расстояние от глаз игрока до коробки установки, с которого можно поставить аппарат, блоков. */
        private const val INSTALL_MAX_DISTANCE = 3.0

        /** Допуск сервера на рассинхрон клиента при проверке дальности установки, блоков. */
        private const val INSTALL_SERVER_TOLERANCE = 0.5

        /** Отладка установки: показывать над хотбаром, почему клик аппаратом не ставит его. Выключить после проверки. */
        const val INSTALL_DEBUG = false

        /**
         * Причина, по которой аппарат не встал, для ближайшей пусковой в 8 блоках (или null, если пусковых рядом нет).
         * Показывает размер коробки и расстояния, чтобы было видно, что считает игра.
         */
        @JvmStatic
        fun installFailReason(player: Player): String? {
            val eye = player.eyePosition
            val look = player.lookAngle
            val near = player.level().getEntitiesOfClass(WingDroneLauncherEntity::class.java, player.boundingBox.inflate(8.0))
                .minByOrNull { it.distanceToInstallBox(eye) } ?: return null
            val side = if (player.level().isClientSide) "клиент" else "сервер"
            val box = near.installBox()
            val dim = "коробка %.1fx%.1fx%.1f".format(box.xsize, box.ysize, box.zsize)
            val toBox = "до коробки %.2f".format(near.distanceToInstallBox(eye))
            val ray = near.installRayDistance(eye, look, INSTALL_MAX_DISTANCE + 1.0)
            val why = when {
                !near.isDeployed() -> "не развёрнута"
                near.hasDrone() -> "рельса занята"
                near.locked -> "замок"
                ray < 0.0 -> "луч взгляда мимо коробки"
                ray > INSTALL_MAX_DISTANCE -> "дальше %.1f блока (луч %.2f)".format(INSTALL_MAX_DISTANCE, ray)
                else -> "перед коробкой блок (луч %.2f)".format(ray)
            }
            return "[установка/$side] $why; $dim; $toBox"
        }

        /**
         * Пусковая, на которую игрок смотрит и куда можно поставить аппарат: ближайшая по лучу взгляда из подходящих.
         * Луч длиной до [INSTALL_MAX_DISTANCE] (три блока; на сервере плюс [INSTALL_SERVER_TOLERANCE]) должен попасть в любую точку коробки установки (весь хитбокс пусковой
         * с запасом), а не только в узкую деталь, куда попадает обычный прицел сущности.
         */
        @JvmStatic
        @JvmOverloads
        fun findForInstall(player: Player, maxDistance: Double = Double.MAX_VALUE): WingDroneLauncherEntity? {
            val eye = player.eyePosition
            val look = player.lookAngle
            // Сервер получает взгляд с небольшим расхождением от клиента: без допуска клик у самой границы три блока проходил на клиенте и пропадал на сервере
            val reach = INSTALL_MAX_DISTANCE + if (player.level().isClientSide) 0.0 else INSTALL_SERVER_TOLERANCE
            val area = player.boundingBox.inflate(reach + 6.0)
            var best: WingDroneLauncherEntity? = null
            var bestDist = Double.MAX_VALUE
            for (l in player.level().getEntitiesOfClass(WingDroneLauncherEntity::class.java, area)) {
                if (!l.canAcceptDrone()) continue
                val d = l.installRayDistance(eye, look, reach)
                if (d < 0.0 || d > maxDistance || d >= bestDist) continue
                // Только по видимому хитбоксу: если между глазами и хитбоксом стоит блок, луч упирается в него и установки нет
                val level = player.level()
                val blockHit = level.clip(
                    net.minecraft.world.level.ClipContext(
                        eye, eye.add(look.scale(d)),
                        net.minecraft.world.level.ClipContext.Block.OUTLINE,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, player
                    )
                )
                if (blockHit.type != net.minecraft.world.phys.HitResult.Type.MISS) continue
                run {
                    bestDist = d
                    best = l
                }
            }
            return best
        }

        /** Основание + сошки + участки рельсы. */
        private const val PART_COUNT = 2 + RAIL_SEGMENTS

        /** Масштаб модели аппарата на рельсе (как DRONE_SCALE в WingDroneLauncherRenderer). */
        private const val DRONE_SCALE = 0.6

        /** Минимальная полувысота OBB тонкого крыла для клика/прицела, пиксели рельсы. */
        private const val DRONE_OBB_MIN_HALF_HEIGHT_PX = 1.6

        /** Сколько тиков после взрыва своего аппарата установка не получает урон от взрывов. */
        private const val SELF_BLAST_GRACE_TICKS = 40L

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

        /** Твёрдые части не ниже этого (блоков над землёй): выше шага игрока 0.6, на установку нельзя «шагнуть». */
        private const val MIN_SOLID_HEIGHT = 0.65
        /**
         * Высота твёрдых частей самой установки (основание, сошки, рельса): как коробка миномёта (1.4). Ниже было 0.65:
         * на такую часть можно было шагнуть или запрыгнуть и оказаться внутри неё, где выталкивание удерживало игрока.
         */
        private const val LAUNCHER_SOLID_HEIGHT = 1.4
        /** Выталкивание из части включается только при заходе глубже этого (блоков): меньше решает сам движок. */
        /** Допуск проверки места при установке, блоков. */
        private const val PLACEMENT_MARGIN = 0.02

        /** Сколько блоков после конца рельсы путь должен быть свободен для взлёта. */
        /** Коридор запуска (3 в ширину = хитбокс аппарата 3,0, 4 в длину = модель 2,6 + рельса 1 + запас): длина (блоков), блоков свободно с каждой стороны от центральной линии и половина ширины ячейки проверки (чуть больше 0,5: ячейки перекрываются на диагонали). */
        private const val LAUNCH_LENGTH_BLOCKS = 3
        private const val LAUNCH_SIDE_BLOCKS = 0
        private const val LAUNCH_CELL_HALF = 0.55

        /** 1,6 с анимации deploy плюс запас, чтобы не обрезать последние кадры. */
        const val DEPLOY_DURATION = 36

        /** Секунды анимации раскладывания, между которыми направляющая поднимается из горизонтали в рабочий угол. */
        private const val DEPLOY_RISE_START = 0.15f
        private const val DEPLOY_RISE_END = 0.85f

        /** Наклон направляющей, зашитый в модель (кость rail повёрнута на 16 градусов). */
        const val BASE_ELEVATION = 16f

        /** Скорость приводов, градусов в тик. */
        // Закон наведения как у миномёта (MortarEntity.travel): за тик проходится половина оставшегося угла,
        // но не больше 20 градусов за тик, и по курсу, и по возвышению.
        // Было: половина оставшегося угла за тик, до 20 градусов за тик с мгновенным стартом (резкий рывок).
        // Стало: разгон и торможение с ограничением ускорения. Платформа: до 5 град/тик (100 град/с), рельса: до 3 град/тик.
        private const val AIM_GAIN = 0.12f

        /** Клиентское сглаживание углов наведения: доля оставшегося угла за тик, порог мгновенного принятия и порог «дошли». */
        private const val CLIENT_AIM_FOLLOW = 0.4f
        private const val CLIENT_AIM_SNAP = 30f
        private const val CLIENT_AIM_EPSILON = 0.02f
        private const val AIM_ACCELERATION = 0.6f
        private const val VELOCITY_EPSILON = 0.02f
        const val MAX_YAW_SPEED = 5f
        const val MAX_PITCH_SPEED = 3f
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

        /** Число ячеек инвентаря пусковой (один ряд, как маленький сундук). */
        const val INVENTORY_SIZE = 9

        /** Как часто (в тиках) пусковая подтягивает энергию из батарей в инвентаре, как A-10. */
        private const val INVENTORY_CHARGE_PERIOD = 20

        /** Минимальный интервал между звуками заправки: длина звука 1,7 с (34 тика) с небольшим запасом. */
        private const val REFUEL_SOUND_COOLDOWN = 36L

        /** Мощность двигателя аппарата на направляющей, проценты 0..100 (синхронизируется для HUD монитора). */
        /** Энергия аппарата на рельсе и ёмкость бака (для HUD); сохраняется и уходит в предмет при снятии. */
        @JvmField
        val DRONE_ENERGY: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val DRONE_CAPACITY: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val RAIL_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val ENGINE_TEMP: EntityDataAccessor<Int> =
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

        /** Без энергии: потолок мощности на рельсе (%), через сколько тиков работы двигатель глохнет, множитель скорости винта. */
        private const val NO_ENERGY_POWER_CAP = 5.0
        private const val NO_ENERGY_STALL_TICKS = 50
        private const val NO_ENERGY_PROP_FACTOR = 0.6f

        /** Мощность по умолчанию на направляющей. */
        const val RAIL_POWER_START = 0

        /** Мощность, с которой аппарат отрывается от направляющей и взлетает (на ней он медленный). */
        const val TAKEOFF_POWER = 15

        /** Высота ячейки проверки пути запуска. Раньше равнялась высоте хитбокса аппарата (1,2); хитбокс стал выше (1,8), а проверка осталась прежней. */
        private const val LAUNCH_CELL_HEIGHT = 1.2

        /** Изменение мощности за тик при зажатой клавише (0 -> 15 за 1,25 секунды, как раскрутка винта). */
        private const val RAIL_POWER_STEP = 0.6

        /** Падение мощности за тик, пока оператор вышел из монитора: 0,5 %/тик, то есть с 15% до нуля за 1,5 с (со 100% за 10 с). */
        private const val RAIL_POWER_IDLE_DECAY = 0.5

        @JvmField
        val CONTROLLER: EntityDataAccessor<String> =
            SynchedEntityData.defineId(WingDroneLauncherEntity::class.java, EntityDataSerializers.STRING)

        /** Раскрутка винта 3 секунды, как в анимации engine_start и звуке wing_drone_engine_start. */
        const val ENGINE_SPINUP_TICKS = 60

        /** Сколько тиков помнится нажатие пробела, пока двигатель раскручивается (5 с). */
        private const val LAUNCH_REQUEST_TICKS = 100L

        /** Сколько тиков после раскрутки винта дым остаётся усиленным (2 секунды), потом становится обычным. */
        private const val EXHAUST_STRONG_EXTRA_TICKS = 40

        /** Скорость винта на полных оборотах, градусов в тик (2400 °/с). */
        const val PROPELLER_MAX_SPEED = 120.0

        /** Как быстро (доля разницы за тик) винт выходит на обороты новой мощности. */
        private const val PROPELLER_POWER_SMOOTHING = 0.15f

        /** Выбег винта после остановки двигателя: доля скорости за тик и скорость (градусов за тик), ниже которой винт стоит. */
        private const val PROPELLER_COAST_DECAY = 0.92f
        private const val PROPELLER_COAST_MIN_SPEED = 0.3f

        /** Верхняя граница счётчика, чтобы он не рос бесконечно. */
        private const val ENGINE_TICKS_CAP = 1_000_000

        private val PLACE_DRONE: RawAnimation = RawAnimation.begin().thenPlay("animation.wing_drone_launcher.place_drone")

        private val IDLE: RawAnimation = RawAnimation.begin().thenLoop("animation.wing_drone_launcher.idle")


    }
}
