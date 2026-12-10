package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneFlybyClient
import com.atsuishio.superbwarfare.client.WingDroneStallClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.network.message.receive.ExplosionParticleMessage
import com.atsuishio.superbwarfare.network.message.receive.ShakeClientMessage
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.TicketType
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MoverType
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Explosion
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import net.minecraftforge.event.ForgeEventFactory
import net.minecraftforge.network.NetworkHooks
import software.bernie.geckolib.animatable.GeoEntity
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.util.GeckoLibUtil
import java.util.Optional
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Отдельная игровая сущность аппарата. Не наследуется от DroneEntity:
 * механика FPV и его монитор остаются независимыми.
 *
 * Фазы полёта (всё моделируется только на сервере, клиент получает позицию пакетами):
 *  1. Рельса: равноускоренное движение по направляющей на расстояние [RAIL_DISTANCE] за [RAIL_TICKS] тиков,
 *     без столкновений и без управления.
 *  2. Взлёт: первые [TAKEOFF_TICKS] тиков после схода с рельсы аппарат плавно выходит на набор высоты.
 *  3. Обычный полёт с управлением с монитора.
 *
 * Полёт здесь аркадный и предназначен только для игрового мира Minecraft.
 */
class WingDroneEntity(type: EntityType<out WingDroneEntity>, level: Level) : Entity(type, level), GeoEntity {
    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    private var propellerAngle = 0f
    private var previousPropellerAngle = 0f
    private var bank = 0f
    private var previousBank = 0f
    /** Положение рулей: -1..1, плавно следует за вводом. yaw: +1 поворот влево, pitch: +1 нос вверх. */
    private var yawSurface = 0f
    private var previousYawSurface = 0f
    private var pitchSurface = 0f
    private var previousPitchSurface = 0f
    /** Сглаженные углы подвеса камеры (для модели). */
    private var gimbalYaw = 0f
    private var previousGimbalYaw = 0f
    private var gimbalPitch = 0f
    private var previousGimbalPitch = 0f
    private var flightTicks = 0

    /** Состояние двигателя в полёте: сглаженная мощность винта (клиент и сервер) и таймер фазы (сервер). */
    private var propellerPower = 1f
    private var stallTimer = 0

    /** Рычаг мощности двигателя оператора: доля от разгонной скорости, от [THROTTLE_MIN] до 1 (только сервер). */
    private var throttle = 1.0

    /** Клиент: предыдущее состояние двигателя, чтобы заметить смену и сыграть звук. */
    private var lastEngineState = 0
    private var controllerId: String = "none"
    private var steeringInput: Short = 0
    private var lastInputTime = 0L

    // Клиент: состояние звука пролёта (см. WingDroneFlybyClient)
    @JvmField
    var flybyCooldown = 0

    @JvmField
    var lastPlayerDistance = -1.0

    // Связь с оператором (только сервер): сколько тиков подряд монитора нет, был ли он вообще, потеряна ли связь насовсем.
    private var noSignalTicks = 0
    private var everConnected = false
    private var signalLost = false
    private var signalLostTicks = 0

    // Здоровье (только сервер): у FPV 5, у этого аппарата по умолчанию 10, см. WingDroneConfig.MAX_HEALTH.
    // Значение хранится как «полученный урон», чтобы смена max_health в конфиге не лечила и не убивала аппарат.
    private var damageTaken = 0f
    private var detonated = false

    // Целевой тангаж хранится отдельно от фактического угла (только сервер).
    private var desiredPitch = 0f

    // Фаза рельсы: railTicks == RAIL_TICKS означает, что аппарат уже сошёл с рельсы (или появился без пусковой).
    private var railTicks = RAIL_TICKS
    private var railStart: Vec3 = Vec3.ZERO
    private var railYaw = 0f
    private var railElevation = 0f

    init {
        setNoGravity(true)
    }

    override fun defineSynchedData() {
        entityData.define(FLIGHT_TICKS, 0)
        entityData.define(SIGNAL_STATE, 0)
        entityData.define(CONTROL_RANGE, 0)
        entityData.define(STEERING, 0)
        entityData.define(ENGINE_STATE, 0)
        entityData.define(ENGINE_POWER, 0)
        entityData.define(CAMERA_YAW, 0f)
        entityData.define(CAMERA_PITCH, 0f)
        entityData.define(LAUNCH_POS, Optional.empty())
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        tag.putInt("FlightTicks", flightTicks)
        tag.putDouble("Throttle", throttle)
        tag.putFloat("PropellerAngle", propellerAngle)
        tag.putFloat("Bank", bank)
        tag.putFloat("DesiredPitch", desiredPitch)
        tag.putString("Controller", controllerId)
        tag.putInt("NoSignalTicks", noSignalTicks)
        tag.putBoolean("EverConnected", everConnected)
        tag.putBoolean("SignalLost", signalLost)
        entityData.get(LAUNCH_POS).ifPresent {
            tag.putDouble("LaunchX", it.x.toDouble())
            tag.putDouble("LaunchY", it.y.toDouble())
            tag.putDouble("LaunchZ", it.z.toDouble())
        }
        tag.putFloat("DamageTaken", damageTaken)
        tag.putInt("RailTicks", railTicks)
        tag.putDouble("RailStartX", railStart.x)
        tag.putDouble("RailStartY", railStart.y)
        tag.putDouble("RailStartZ", railStart.z)
        tag.putFloat("RailYaw", railYaw)
        tag.putFloat("RailElevation", railElevation)
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        if (tag.contains("FlightTicks")) flightTicks = tag.getInt("FlightTicks")
        if (tag.contains("Throttle")) throttle = tag.getDouble("Throttle").coerceIn(THROTTLE_MIN, 1.0)
        if (tag.contains("PropellerAngle")) propellerAngle = tag.getFloat("PropellerAngle")
        if (tag.contains("Bank")) bank = tag.getFloat("Bank")
        if (tag.contains("DesiredPitch")) desiredPitch = tag.getFloat("DesiredPitch")
        if (tag.contains("Controller")) controllerId = tag.getString("Controller")
        noSignalTicks = tag.getInt("NoSignalTicks")
        everConnected = tag.getBoolean("EverConnected")
        signalLost = tag.getBoolean("SignalLost")
        if (tag.contains("LaunchX")) {
            entityData.set(
                LAUNCH_POS,
                Optional.of(BlockPos.containing(tag.getDouble("LaunchX"), tag.getDouble("LaunchY"), tag.getDouble("LaunchZ")))
            )
        }
        if (tag.contains("DamageTaken")) damageTaken = tag.getFloat("DamageTaken").coerceAtLeast(0f)
        if (tag.contains("RailTicks")) railTicks = tag.getInt("RailTicks")
        if (tag.contains("RailStartX")) {
            railStart = Vec3(tag.getDouble("RailStartX"), tag.getDouble("RailStartY"), tag.getDouble("RailStartZ"))
        }
        if (tag.contains("RailYaw")) railYaw = tag.getFloat("RailYaw")
        if (tag.contains("RailElevation")) railElevation = tag.getFloat("RailElevation")
        previousPropellerAngle = propellerAngle
        previousBank = bank
        lastInputTime = level().gameTime
        // Клиентские анимации (взлёт, падение) читают синхронизируемые поля, а не серверные счётчики
        entityData.set(FLIGHT_TICKS, flightTicks)
        if (signalLost) entityData.set(SIGNAL_STATE, -1)
    }

    override fun tick() {
        super.tick()
        previousPropellerAngle = propellerAngle
        previousBank = bank
        previousYawSurface = yawSurface
        previousPitchSurface = pitchSurface
        previousGimbalYaw = gimbalYaw
        previousGimbalPitch = gimbalPitch
        // Мощность винта плавно следует за состоянием двигателя: при остановке винт затухает, при запуске раскручивается
        val enginePower = when (entityData.get(ENGINE_STATE)) {
            ENGINE_STALLED -> 0.05f
            ENGINE_RESTARTING -> 0.4f
            else -> 1f
        }
        propellerPower += (enginePower - propellerPower) * 0.1f
        propellerAngle = (propellerAngle + PROPELLER_STEP * propellerPower) % 360f

        // Физика только на сервере: клиент не симулирует полёт, иначе он расходится с сервером.
        if (!level().isClientSide) {
            if (railTicks < RAIL_TICKS) tickRail() else tickFlight()
        }
        updateBank()
        updateControlSurfaces()
        if (level().isClientSide) {
            WingDroneFlybyClient.tick(this)
            val engineState = entityData.get(ENGINE_STATE)
            if (engineState != lastEngineState) {
                WingDroneStallClient.onStateChange(this, lastEngineState, engineState)
                lastEngineState = engineState
            }
            if (isCrashing()) spawnCrashSmoke() else spawnExhaustSmoke(engineState)
        }
    }

    /** Состояние двигателя: 0 работает, 1 заглох, 2 запускается снова (синхронизируется всем клиентам). */
    fun getEngineState(): Int = entityData.get(ENGINE_STATE)

    /** Точка среза выхлопной трубы в мире и направление «назад» (в рендере модель поворачивается только по курсу). */
    fun getExhaustBack(): Vec3 {
        val forward = Vec3.directionFromRotation(0f, yRot)
        return Vec3(-forward.x, 0.0, -forward.z)
    }

    fun getExhaustMuzzle(): Vec3 {
        val back = getExhaustBack()
        return Vec3(
            x + back.x * WingDroneExhaustClient.BACK,
            y + WingDroneExhaustClient.UP,
            z + back.z * WingDroneExhaustClient.BACK
        )
    }

    /**
     * Случайная остановка двигателя в полёте (только сервер): заглох (тишина и падение скорости), затем стартёр
     * и двигатель снова схватывает. Звуки играет клиент по смене состояния.
     */
    private fun tickEngineStall() {
        val state = entityData.get(ENGINE_STATE)
        if (signalLost) {
            if (state != ENGINE_RUNNING) entityData.set(ENGINE_STATE, ENGINE_RUNNING)
            stallTimer = 0
            return
        }
        if (state == ENGINE_RUNNING) {
            val chance = WingDroneConfig.ENGINE_STALL_CHANCE.get() / 20.0
            if (chance > 0.0 && flightTicks > STALL_MIN_FLIGHT_TICKS && random.nextDouble() < chance) {
                stallTimer = STALL_DEAD_MIN_TICKS + random.nextInt(STALL_DEAD_EXTRA_TICKS)
                entityData.set(ENGINE_STATE, ENGINE_STALLED)
            }
        } else if (--stallTimer <= 0) {
            if (state == ENGINE_STALLED) {
                stallTimer = STALL_RESTART_TICKS
                entityData.set(ENGINE_STATE, ENGINE_RESTARTING)
            } else {
                entityData.set(ENGINE_STATE, ENGINE_RUNNING)
            }
        }
    }

    /** Дым из выхлопной трубы (только клиент): обычный в полёте, усиленный при запуске после остановки, нет при заглохшем. */
    private fun spawnExhaustSmoke(engineState: Int) {
        if (engineState == ENGINE_STALLED) return
        WingDroneExhaustClient.emit(level(), getExhaustMuzzle(), getExhaustBack(), engineState == ENGINE_RESTARTING, tickCount)
    }

    /** Дымный след у падающего аппарата (только клиент). */
    private fun spawnCrashSmoke() {
        if (tickCount % 2 != 0) return
        val random = level().random
        level().addParticle(
            ParticleTypes.LARGE_SMOKE,
            x + (random.nextDouble() - 0.5) * 0.3, y + 0.1, z + (random.nextDouble() - 0.5) * 0.3,
            0.0, 0.02, 0.0
        )
        if (tickCount % 6 == 0) {
            level().addParticle(ParticleTypes.FLAME, x, y, z, 0.0, 0.0, 0.0)
        }
    }

    /** Разгон по направляющей: равноускоренно, без столкновений, без управления. */
    private fun tickRail() {
        if (railStart == Vec3.ZERO && railTicks == 0) railStart = position()
        railTicks++
        val t = railTicks.toDouble()
        entityData.set(ENGINE_POWER, (WingDroneConfig.BASE_SPEED.get() / WingDroneConfig.MAX_SPEED.get() * 100.0).toInt().coerceIn(0, 100))
        val direction = Vec3.directionFromRotation(-railElevation, railYaw).normalize()
        val distance = 0.5 * RAIL_ACCEL * t * t
        val pos = railStart.add(direction.scale(distance))
        setPos(pos.x, pos.y, pos.z)
        deltaMovement = direction.scale(RAIL_ACCEL * t)
        yRot = railYaw
        xRot = -railElevation
        if (railTicks >= RAIL_TICKS) {
            // Отделение: дальше обычный полёт, скорость плавно нарастает с текущей.
            flightTicks = 0
            lastInputTime = level().gameTime
            level().playSound(null, x, y, z, ModSounds.WING_DRONE_LAUNCHER_RELEASE.get(), SoundSource.NEUTRAL, 1.2f, 1.1f)
        }
    }

    private fun tickFlight() {
        keepChunkTicking()
        updateSignal()
        tickEngineStall()

        // Нет свежих команд с монитора (вышел, умер, сменил слот): сбрасываем ввод, чтобы он не залипал.
        if (steeringInput != 0.toShort() && level().gameTime - lastInputTime > INPUT_TIMEOUT_TICKS) {
            steeringInput = 0
        }

        if (signalLost) steeringInput = 0
        // Ввод синхронизируется с клиентами, чтобы рули и элевоны двигались так же, как у оператора
        entityData.set(STEERING, steeringInput.toInt() and 0b1111)
        val steerLeft = (steeringInput.toInt() and 0b1) != 0
        val steerRight = (steeringInput.toInt() and 0b10) != 0
        if (steerLeft xor steerRight) {
            yRot += if (steerLeft) -YAW_RATE else YAW_RATE
        }
        val pitchUp = (steeringInput.toInt() and 0b100) != 0
        val pitchDown = (steeringInput.toInt() and 0b1000) != 0
        if (signalLost) {
            // Связи нет: нос быстро, но постепенно опускается (фиксированная скорость наклона), траектория
            // изгибается дугой, потому что вектор скорости отстаёт от направления корпуса
            desiredPitch = (desiredPitch + LOST_SIGNAL_PITCH_RATE).coerceAtMost(LOST_SIGNAL_MAX_PITCH)
        } else if (pitchUp xor pitchDown) {
            desiredPitch = (desiredPitch + if (pitchUp) -PITCH_RATE else PITCH_RATE).coerceIn(-32f, 32f)
        } else if (flightTicks < TAKEOFF_TICKS) {
            // Взлёт: без ввода тангаж плавно уходит к умеренному набору высоты.
            desiredPitch = Mth.lerp(0.05f, desiredPitch, TAKEOFF_CLIMB_PITCH)
        }
        xRot = Mth.lerp(0.18f, xRot, desiredPitch)

        val maxSpeed = WingDroneConfig.MAX_SPEED.get()
        val baseSpeed = WingDroneConfig.BASE_SPEED.get()
        val rampTicks = WingDroneConfig.SPEED_RAMP_TICKS.get().coerceAtLeast(1)
        val speedRamp = (maxSpeed - baseSpeed) / rampTicks
        // Ctrl добавляет мощность, Shift убавляет: чуть ниже или выше обычной разгонной скорости
        val throttleUp = (steeringInput.toInt() and 0b10000) != 0
        val throttleDown = (steeringInput.toInt() and 0b100000) != 0
        if (!signalLost && (throttleUp xor throttleDown)) {
            throttle = (throttle + if (throttleUp) THROTTLE_STEP else -THROTTLE_STEP).coerceIn(THROTTLE_MIN, 1.0)
        }
        val speed = (baseSpeed + flightTicks.coerceAtMost(rampTicks) * speedRamp).coerceAtMost(maxSpeed) *
            throttle * (if (entityData.get(ENGINE_STATE) != ENGINE_RUNNING) STALL_SPEED_FACTOR else 1.0)
        // Мощность для HUD: целевая скорость в процентах от максимальной (растёт на разгоне, зависит от рычага и остановки)
        entityData.set(ENGINE_POWER, (speed / maxSpeed * 100.0).toInt().coerceIn(0, 100))
        val direction = Vec3.directionFromRotation(xRot, yRot).normalize()
        deltaMovement = deltaMovement.lerp(direction.scale(speed), 0.075)
        // Небольшая аркадная компенсация снижения удерживает полёт без постоянного подруливания.
        // При потере связи компенсации нет, аппарат снижается.
        if (!signalLost) deltaMovement = deltaMovement.add(0.0, 0.0035, 0.0)
        else deltaMovement = deltaMovement.add(0.0, -LOST_SIGNAL_GRAVITY, 0.0)
        flightTicks++
        entityData.set(FLIGHT_TICKS, flightTicks)

        move(MoverType.SELF, deltaMovement)

        // Первые тики после схода с рельсы столкновения не взрывают аппарат (старт рядом с препятствием).
        // Вода и пустота не дают столкновения, но снижающийся без связи аппарат не должен улетать в них бесконечно.
        val fellInFluid = signalLost && (isInWater || isInLava || y < level().minBuildHeight)
        if (fellInFluid) {
            shotDown()
            return
        }
        if (flightTicks <= COLLISION_GRACE_TICKS) return
        // Любое столкновение на любой скорости (блок, земля, существо, техника, другой аппарат) отнимает всё здоровье
        val other = findCollidingEntity()
        if (other != null || onGround() || horizontalCollision || verticalCollision) {
            if (other is WingDroneEntity) other.shotDown()
            shotDown()
        }
    }

    /**
     * Сущность на пути аппарата: другой аппарат, живое существо, техника мода, лодка и т.п. Пули, предметы, пусковая
     * и наблюдатели не считаются. Рамка чуть шире корпуса и вытянута по движению: на скорости до 1 блока в тик
     * встроенные коллизии движка не всегда успевают сработать.
     */
    private fun findCollidingEntity(): Entity? {
        val box = boundingBox.inflate(0.1).expandTowards(deltaMovement)
        return level().getEntities(this, box) { e ->
            e.isAlive && !e.isSpectator && e !is WingDroneLauncherEntity &&
                (e is WingDroneEntity || e is LivingEntity || e.canBeCollidedWith())
        }.firstOrNull()
    }

    private enum class Link { OK, NO_MONITOR, OUT_OF_RANGE }

    /**
     * Состояние связи (только сервер). Связь есть, если подключённый игрок онлайн в том же измерении, держит в основной
     * руке свой монитор в режиме управления и находится в пределах [controlRange]. Не зависит от пакетов клавиш.
     */
    private fun checkLink(): Link {
        val player = EntityFindUtil.findPlayer(level(), controllerId) ?: return Link.NO_MONITOR
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return Link.NO_MONITOR
        val tag = stack.tag ?: return Link.NO_MONITOR
        val using = tag.getBoolean(WingDroneMonitorItem.USING) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        if (!using) return Link.NO_MONITOR
        if (max(abs(player.x - x), abs(player.z - z)) > currentControlRange()) return Link.OUT_OF_RANGE
        return Link.OK
    }

    /** Дальность управления сейчас, исходя из настроек сервера. */
    private fun currentControlRange(): Double {
        val auto = controlRange((level() as? ServerLevel)?.server?.playerList?.viewDistance ?: 10)
        val cap = WingDroneConfig.MAX_CONTROL_RANGE.get()
        return if (cap > 0) minOf(auto, cap.toDouble()) else auto
    }

    /**
     * Обычный дрон замирает за дистанцией симуляции, а этот продолжает лететь: пока он в воздухе, чанк под ним
     * удерживается обрабатывающим сущности (как у летящей жемчужины Края). Видимость для оператора ограничена
     * дальностью трекинга сущностей сервера, поэтому предел управления ставится на неё, см. [controlRange].
     */
    private fun keepChunkTicking() {
        val serverLevel = level() as? ServerLevel ?: return
        if (WingDroneConfig.KEEP_CHUNK_LOADED.get()) {
            serverLevel.chunkSource.addRegionTicket(CHUNK_TICKET, chunkPosition(), 2, id)
        }
        val range = currentControlRange().toInt()
        if (entityData.get(CONTROL_RANGE) != range) entityData.set(CONTROL_RANGE, range)
    }

    private fun setSignalState(value: Int) {
        if (entityData.get(SIGNAL_STATE) != value) entityData.set(SIGNAL_STATE, value)
    }

    /**
     * Обратный отсчёт потери связи. Если связи нет дольше signal_loss_seconds конфига (по умолчанию 3 с), она теряется насовсем:
     * аппарат снижается и взрывается при ударе. Пока оператор ни разу не подключался (игрок после запуска ещё берёт
     * монитор в руку), запас увеличен до first_connect_seconds (по умолчанию 10 с). Возврат в зону или монитора в руку до конца отсчёта
     * сбрасывает его. Предупреждение рисует HUD монитора (см. WingDroneHudOverlay), сообщений над хотбаром нет.
     */
    private fun updateSignal() {
        if (signalLost) {
            // Несколько секунд оператор видит шум и «связь потеряна», затем монитор отключается (см. isMonitorShutdown)
            if (signalLostTicks < SIGNAL_LOST_SHUTDOWN_TICKS) signalLostTicks++
            return
        }
        val link = checkLink()
        if (link == Link.OK) {
            everConnected = true
            noSignalTicks = 0
            setSignalState(0)
            return
        }
        noSignalTicks++
        val seconds = if (everConnected) WingDroneConfig.SIGNAL_LOSS_SECONDS.get() else WingDroneConfig.FIRST_CONNECT_SECONDS.get()
        val limit = (seconds * 20.0).toInt()
        val left = limit - noSignalTicks
        if (left < 0) {
            signalLost = true
            steeringInput = 0
            setSignalState(-1)
            level().playSound(null, x, y, z, ModSounds.WING_DRONE_ENGINE_STOP.get(), SoundSource.NEUTRAL, 2f, 0.9f)
            return
        }
        setSignalState(left + 1)
    }

    /** Потеряна ли связь с оператором (аппарат снижается). Только сервер: на клиенте используйте [isCrashing]. */
    fun isSignalLost(): Boolean = signalLost

    /** Связь потеряна достаточно давно: монитор оператора должен выключиться и отключиться (читает WingDroneMonitorItem). */
    fun isMonitorShutdown(): Boolean = signalLost && signalLostTicks >= SIGNAL_LOST_SHUTDOWN_TICKS

    /** Падает ли аппарат без связи. Работает и на клиенте (берётся из синхронизируемого SIGNAL_STATE). */
    fun isCrashing(): Boolean = entityData.get(SIGNAL_STATE) < 0

    /** Крен следует за изменением курса и плавно возвращается к нейтрали. Работает и на клиенте. */
    private fun updateBank() {
        val horizontalSpeed = sqrt(deltaMovement.x * deltaMovement.x + deltaMovement.z * deltaMovement.z)
        val velocityYaw = if (horizontalSpeed > 0.015) {
            Math.toDegrees(atan2(-deltaMovement.x, deltaMovement.z)).toFloat()
        } else yRot
        val yawDelta = Mth.wrapDegrees(velocityYaw - yRot).coerceIn(-28f, 28f)
        bank = Mth.lerp(0.16f, bank, (-yawDelta * 0.75f).coerceIn(-22f, 22f))
    }

    /**
     * Рули следуют за вводом оператора (клавиши синхронизируются в STEERING), поэтому работают и у наблюдателей.
     * Без управления (рельса, потеря связи) команды плавно возвращаются к нулю.
     */
    private fun updateControlSurfaces() {
        val keys = entityData.get(STEERING)
        val left = (keys and 0b1) != 0
        val right = (keys and 0b10) != 0
        val up = (keys and 0b100) != 0
        val down = (keys and 0b1000) != 0
        val targetYaw = if (left xor right) (if (left) 1f else -1f) else 0f
        val targetPitch = if (up xor down) (if (up) 1f else -1f) else 0f
        yawSurface = Mth.lerp(SURFACE_SMOOTHING, yawSurface, targetYaw)
        pitchSurface = Mth.lerp(SURFACE_SMOOTHING, pitchSurface, targetPitch)
        gimbalYaw = Mth.lerp(GIMBAL_SMOOTHING, gimbalYaw, entityData.get(CAMERA_YAW))
        gimbalPitch = Mth.lerp(GIMBAL_SMOOTHING, gimbalPitch, entityData.get(CAMERA_PITCH))
    }

    /** Угол подвеса камеры относительно корпуса, градусы: yaw положительный вправо, pitch положительный вниз. */
    fun getGimbalYaw(partialTick: Float): Float = Mth.lerp(partialTick, previousGimbalYaw, gimbalYaw)

    fun getGimbalPitch(partialTick: Float): Float = Mth.lerp(partialTick, previousGimbalPitch, gimbalPitch)

    /** Команда курса для руля направления и элевонов: +1 влево, -1 вправо. */
    fun getYawSurface(partialTick: Float): Float = Mth.lerp(partialTick, previousYawSurface, yawSurface)

    /** Команда тангажа для элевонов: +1 нос вверх, -1 нос вниз. */
    fun getPitchSurface(partialTick: Float): Float = Mth.lerp(partialTick, previousPitchSurface, pitchSurface)

    fun getPropellerAngle(partialTick: Float): Float =
        Mth.rotLerp(partialTick, previousPropellerAngle, propellerAngle)

    fun getBank(partialTick: Float): Float = Mth.lerp(partialTick, previousBank, bank)

    /** Идёт ли ещё разгон по направляющей. */
    fun isOnRail(): Boolean = railTicks < RAIL_TICKS

    fun getFlightDistance(): Double = position().distanceTo(getLaunchPosition())

    /** Точка запуска синхронизируется с клиентом (нужна HUD). Если не задана, расстояние считается от самого аппарата. */
    fun setLaunchPosition(pos: Vec3) {
        entityData.set(LAUNCH_POS, Optional.of(BlockPos.containing(pos)))
    }

    fun getLaunchPosition(): Vec3 =
        entityData.get(LAUNCH_POS).map { Vec3.atBottomCenterOf(it) }.orElseGet { position() }

    /**
     * Подготовка к запуску с пусковой: аппарат стоит в начале рельсы (текущая позиция),
     * направление задаётся углом поворота платформы и углом возвышения направляющей.
     */
    fun prepareForLaunch(yaw: Float, elevation: Float) {
        railStart = position()
        railYaw = yaw
        railElevation = elevation
        railTicks = 0
        yRot = yaw
        yRotO = yaw
        xRot = -elevation
        xRotO = -elevation
        desiredPitch = (-elevation).coerceIn(-28f, 28f)
        deltaMovement = Vec3.ZERO
        lastInputTime = level().gameTime
    }

    /** Другие сущности (игроки, мобы, другой аппарат) упираются в корпус, а не проходят сквозь него. */
    override fun canBeCollidedWith(): Boolean = !isRemoved

    /** Сам аппарат проходит сквозь пусковые (они стали твёрдыми для остальных), иначе он застревал бы на собственной установке при взлёте. */
    override fun canCollideWith(other: Entity): Boolean =
        other !is WingDroneLauncherEntity && super.canCollideWith(other)

    /** Пули мода находят цель только среди сущностей с isPickable, поэтому аппарат должен быть «твёрдым» для них. */
    override fun isPickable(): Boolean = !isRemoved

    /** Максимальное и текущее здоровье (сервер и клиент знают только максимум из конфига, текущее считает сервер). */
    fun getMaxHealth(): Float = WingDroneConfig.MAX_HEALTH.get().toFloat()

    fun getHealth(): Float = (getMaxHealth() - damageTaken).coerceAtLeast(0f)

    /**
     * Урон по аппарату (только сервер): любой урон (пули, взрывы, стрелы и т.д.) отнимает реальное значение от
     * здоровья [WingDroneConfig.MAX_HEALTH]. Когда здоровье кончается, аппарат взрывается на месте тем же взрывом,
     * что и при ударе о землю.
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (level().isClientSide || isRemoved || detonated) return false
        if (isInvulnerableTo(source) || source.`is`(ModTags.DamageTypes.VEHICLE_IMMUNE)) return false
        if (amount <= 0f) return false
        // Лом (удар в ближнем бою) ломает аппарат вдвое сильнее обычного урона
        val melee = source.directEntity as? net.minecraft.world.entity.player.Player
        val crowbar = melee != null && melee.mainHandItem.`is`(ModTags.Items.TOOLS_CROWBAR)
        damageTaken += if (crowbar) amount * CROWBAR_DAMAGE_MULTIPLIER else amount
        if (damageTaken >= getMaxHealth()) {
            shotDown()
        } else {
            level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 0.4f, 1.8f)
            (level() as? ServerLevel)?.sendParticles(ParticleTypes.CRIT, x, y, z, 6, 0.2, 0.2, 0.2, 0.15)
        }
        return true
    }

    /** Сбит: взрыв на месте, как при ударе, и удаление сущности (повторный вызов невозможен). */
    fun shotDown() {
        if (detonated) return
        detonated = true
        detonateOnImpact()
        discard()
    }

    private fun detonateOnImpact() {
        detonated = true
        // Красные блоки редстоуна защищены только от взрыва этой сущности; общие настройки взрывов не меняются.
        val calculator = object : ExplosionDamageCalculator() {
            override fun shouldBlockExplode(
                explosion: Explosion,
                level: BlockGetter,
                pos: BlockPos,
                state: BlockState,
                power: Float
            ): Boolean {
                if (state.`is`(Blocks.REDSTONE_BLOCK)) return false
                return super.shouldBlockExplode(explosion, level, pos, state, power)
            }
        }
        level().playSound(null, x, y, z, ModSounds.WING_DRONE_EXPLOSION.get(), SoundSource.BLOCKS, 4f, 1f)
        val damage = WingDroneConfig.EXPLOSION_DAMAGE.get().toFloat()
        val radius = WingDroneConfig.EXPLOSION_RADIUS.get().toFloat()
        val blockInteraction = if (WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()) {
            Explosion.BlockInteraction.DESTROY
        } else Explosion.BlockInteraction.KEEP
        val explosion = CustomExplosion(
            level(), this, null, calculator,
            damage, x, y, z, radius, blockInteraction
        )
        explosion.explode()
        ForgeEventFactory.onExplosionStart(level(), explosion)
        explosion.finalizeExplosion(false)

        val serverLevel = level() as? ServerLevel ?: return
        // Тряска экрана: те же значения, что у взрывов мода с таким радиусом (конструкторы CustomExplosion)
        val shakeRadius = radius.coerceAtMost(50f)
        ShakeClientMessage.sendToNearbyPlayers(
            serverLevel, x, y, z,
            (4 * shakeRadius).toDouble(), 20 + 0.2 * shakeRadius, 50 + 0.5 * shakeRadius
        )
        // Частицы взрыва без стандартных звуков мода: звук уже играет wing_drone_explosion
        ExplosionParticleMessage.sendToNearbyPlayers(
            serverLevel, ParticleTool.particleTypeForRadius(radius), position()
        )
    }

    /**
     * ПКМ монитором «Wing Drone» по самому аппарату подключает монитор к нему (иконка монитора меняется).
     * Отключить вручную нельзя. Чужой аппарат подключить нельзя.
     */
    override fun interact(player: net.minecraft.world.entity.player.Player, hand: net.minecraft.world.InteractionHand): net.minecraft.world.InteractionResult {
        val stack = player.getItemInHand(hand)
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return net.minecraft.world.InteractionResult.PASS
        if (level().isClientSide) return net.minecraft.world.InteractionResult.SUCCESS
        val tag = stack.getOrCreateTag()
        val linkedHere = tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        if (player.isShiftKeyDown) {
            // Монитор не отключается вручную: только при потере связи или уничтожении аппарата
            return net.minecraft.world.InteractionResult.PASS
        } else {
            if (linkedHere) return net.minecraft.world.InteractionResult.CONSUME
            // Монитор уже привязан к другому аппарату (или пусковой): подключить его ещё и к этому нельзя
            if (tag.getBoolean(WingDroneMonitorItem.LINKED)) {
                player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("tips.superbwarfare.monitor.already_linked")
                        .withStyle(net.minecraft.ChatFormatting.RED), true
                )
                return net.minecraft.world.InteractionResult.CONSUME
            }
            if (controllerId != "none" && controllerId != player.stringUUID) {
                player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("tips.superbwarfare.wing_drone_monitor.launcher_busy")
                        .withStyle(net.minecraft.ChatFormatting.RED), true
                )
                return net.minecraft.world.InteractionResult.CONSUME
            }
            WingDroneMonitorItem.linkToWingDrone(stack, this, player)
        }
        level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.ARROW_HIT_PLAYER,
            net.minecraft.sounds.SoundSource.PLAYERS, 0.5f, 1f)
        return net.minecraft.world.InteractionResult.CONSUME
    }

    fun setController(playerId: String) {
        controllerId = playerId
    }

    fun getController(): String = controllerId

    /** Углы камеры оператора относительно корпуса (клиент шлёт их при повороте мыши). */
    fun acceptCamera(playerId: String, yaw: Float, pitch: Float) {
        if (controllerId != playerId) return
        if (!yaw.isFinite() || !pitch.isFinite()) return
        entityData.set(CAMERA_YAW, yaw.coerceIn(-CAMERA_MAX_YAW, CAMERA_MAX_YAW))
        entityData.set(CAMERA_PITCH, pitch.coerceIn(CAMERA_MIN_PITCH, CAMERA_MAX_PITCH))
    }

    fun acceptInput(playerId: String, keys: Short) {
        if (controllerId != playerId) return
        steeringInput = keys
        lastInputTime = level().gameTime
    }

    fun clearInput() {
        steeringInput = 0
    }

    override fun registerControllers(controllers: AnimatableManager.ControllerRegistrar) {
        // Выбор анимации по синхронизируемому состоянию, поэтому одинаково работает на клиенте оператора и наблюдателей.
        // Переход в 6 тиков смягчает смену поз: взлёт заканчивается в нейтральной позе, падение начинается из любой.
        controllers.add(AnimationController<WingDroneEntity>(this, "flight", 6) { state ->
            when {
                isCrashing() -> state.setAndContinue(CRASH)
                entityData.get(FLIGHT_TICKS) < TAKEOFF_ANIM_TICKS -> state.setAndContinue(TAKEOFF)
                else -> state.setAndContinue(FLY)
            }
        })
    }

    override fun getAnimatableInstanceCache(): AnimatableInstanceCache = cache

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> =
        NetworkHooks.getEntitySpawningPacket(this)

    companion object {
        /** Сколько тиков после потери связи показывается шум, прежде чем монитор отключится (3 с). */
        const val SIGNAL_LOST_SHUTDOWN_TICKS = 60

        // Скорость, взрыв, связь и дальность настраиваются в серверном конфиге, см. WingDroneConfig.

        /** Скорость поворота курса и изменения тангажа, градусов в тик (подобрано под большую скорость). */
        private const val YAW_RATE = 2.2f
        private const val PITCH_RATE = 1.0f
        private const val PROPELLER_STEP = 120f

        /** Во сколько раз удар ломом сильнее по аппарату, чем обычный урон. */
        private const val CROWBAR_DAMAGE_MULTIPLIER = 2f

        /** Скорость, с которой рули догоняют команду (доля за тик): серво не двигается мгновенно. */
        private const val SURFACE_SMOOTHING = 0.22f
        private const val GIMBAL_SMOOTHING = 0.4f

        /** Пределы поворота камеры относительно корпуса, градусы (pitch положительный вниз). */
        const val CAMERA_MAX_YAW = 135f
        const val CAMERA_MIN_PITCH = -25f
        const val CAMERA_MAX_PITCH = 90f

        /** Разгон по рельсе: расстояние (блоков) за заданное число тиков, ускорение выводится из них. */
        const val RAIL_DISTANCE = 1.4
        const val RAIL_TICKS = 14
        private const val RAIL_ACCEL = 2.0 * RAIL_DISTANCE / (RAIL_TICKS * RAIL_TICKS)

        /** Длительность фазы взлёта и целевой тангаж набора высоты (минус = вверх). */
        private const val TAKEOFF_TICKS = 40
        private const val TAKEOFF_CLIMB_PITCH = -12f

        /** Сколько тиков после схода с рельсы столкновения не приводят к взрыву. */
        private const val COLLISION_GRACE_TICKS = 8

        /** Через сколько тиков без пакетов с монитора ввод считается отпущенным (клиент шлёт раз в 5 тиков). */
        private const val INPUT_TIMEOUT_TICKS = 20L

        /** Потеря связи: нос опускается на 2,2 градуса в тик до 70 градусов вниз, плюс небольшое ускорение вниз. */
        private const val LOST_SIGNAL_PITCH_RATE = 2.2f
        private const val LOST_SIGNAL_MAX_PITCH = 70f
        private const val LOST_SIGNAL_GRAVITY = 0.012

        private val FLY = RawAnimation.begin().thenLoop("animation.wing_drone.fly")

        /**
         * Взлёт: 1,4 с на месте (дрожь на рельсе, отделение, упругий изгиб крыльев), потом обычный полёт.
         * Пока FLIGHT_TICKS меньше [TAKEOFF_ANIM_TICKS] (рельса и первая секунда после неё), играет она.
         */
        private val TAKEOFF = RawAnimation.begin()
            .thenPlay("animation.wing_drone.takeoff")
            .thenLoop("animation.wing_drone.fly")
        private const val TAKEOFF_ANIM_TICKS = 20

        /** Падение без связи: секунда кувырка (crash), затем бесконечное вращение с дрожью крыльев (crash_loop). */
        private val CRASH = RawAnimation.begin()
            .thenPlay("animation.wing_drone.crash")
            .thenLoop("animation.wing_drone.crash_loop")

        @JvmField
        val FLIGHT_TICKS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Для HUD: 0 связь есть, больше 0 идёт отсчёт потери (оставшиеся тики + 1), -1 связь потеряна. */
        @JvmField
        val SIGNAL_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Клавиши оператора (биты: 1 влево, 2 вправо, 4 нос вверх, 8 нос вниз) для анимации рулей. */
        @JvmField
        val STEERING: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Мощность двигателя для HUD, проценты 0..100. */
        @JvmField
        val ENGINE_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Рычаг мощности: минимум 65% от разгонной скорости, изменение за тик при зажатой клавише (около 1,5 секунды от максимума до минимума). */
        private const val THROTTLE_MIN = 0.65
        private const val THROTTLE_STEP = 0.0125

        @JvmField
        val ENGINE_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        const val ENGINE_RUNNING = 0
        const val ENGINE_STALLED = 1
        const val ENGINE_RESTARTING = 2

        /** Остановки двигателя не раньше, чем через 5 секунд полёта. */
        private const val STALL_MIN_FLIGHT_TICKS = 100

        /** Фаза «заглох»: 25–40 тиков тишины, затем стартёр 50 тиков (звук запуска 3 секунды), затем двигатель схватывает. */
        private const val STALL_DEAD_MIN_TICKS = 25
        private const val STALL_DEAD_EXTRA_TICKS = 16
        private const val STALL_RESTART_TICKS = 50

        /** Во время остановки целевая скорость падает до этой доли, потом плавно возвращается. */
        private const val STALL_SPEED_FACTOR = 0.62

        @JvmField
        val CAMERA_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val CAMERA_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        /** Для HUD: предел управления в блоках, который сервер вычислил для этого аппарата. */
        @JvmField
        val CONTROL_RANGE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val CHUNK_TICKET: TicketType<Int> = TicketType.create("superbwarfare_wing_drone", Comparator<Int> { a, b -> a.compareTo(b) }, 20)

        /**
         * Максимальное удаление от оператора по горизонтали. Сервер перестаёт передавать клиенту сущность дальше
         * (view-distance - 1) чанков, тогда пропадает камера, поэтому предел ставится ровно на эту границу. Обычный
         * дрон ограничен ещё и дистанцией симуляции, а этот остаётся в игре за счёт тикета чанка, так что при
         * view-distance больше simulation-distance дальность заметно больше.
         */
        @JvmStatic
        fun controlRange(viewDistanceChunks: Int): Double =
            ((viewDistanceChunks - 1) * 16.0 - 1.0).coerceAtLeast(48.0)

        @JvmField
        val LAUNCH_POS: EntityDataAccessor<Optional<BlockPos>> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.OPTIONAL_BLOCK_POS)
    }
}
