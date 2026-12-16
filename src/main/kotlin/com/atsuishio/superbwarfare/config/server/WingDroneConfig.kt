package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг «Wing Drone» (файл superbwarfare-server.toml, секция wing_drone).
 * Значения читаются в момент использования, поэтому изменения подхватываются после перезагрузки конфига
 * без пересборки мода. Ссылка на этот объект должна стоять в списке ServerConfig, иначе значения не создадутся.
 */
object WingDroneConfig {
    @JvmField
    val INCREMENT = buildServerConfig {
        push("wing_drone")
        push("flight")

        comment("Throttle gain multiplier (A-10 EngineInfo.Increment)")
        comment("Множитель набора тяги (EngineInfo.Increment у A-10)")
        defineInRange("increment", 1.0, 0.1, 5.0)
    }

    @JvmField
    val DECREMENT = buildServerConfig {
        comment("Throttle loss multiplier (A-10 EngineInfo.Decrement)")
        comment("Множитель сброса тяги (EngineInfo.Decrement у A-10)")
        defineInRange("decrement", 1.0, 0.1, 5.0)
    }

    @JvmField
    val PITCH_SPEED = buildServerConfig {
        comment("Pitch rate multiplier (A-10 PitchSpeed)")
        comment("Множитель скорости тангажа (PitchSpeed у A-10)")
        defineInRange("pitch_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val YAW_SPEED = buildServerConfig {
        comment("Yaw rate multiplier (A-10 YawSpeed)")
        comment("Множитель скорости рыскания (YawSpeed у A-10)")
        defineInRange("yaw_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val PASS_THROUGH_LEAVES = buildServerConfig {
        comment("Set true to let the flying drone pass through any leaves (tag minecraft:leaves) without exploding. Other blocks still destroy it")
        comment("true: летящий аппарат проходит сквозь любую листву (тег minecraft:leaves) без взрыва. Остальные блоки по-прежнему его уничтожают")
        define("pass_through_leaves", true).also { pop() }
    }

    @JvmField
    val EXPLOSION_DAMAGE = buildServerConfig {
        push("explosion")

        comment("Explosion damage when the drone is destroyed (impact, shot down, any crash). Default 250: between the RPG (80) and the TM-62 tank mine (450)")
        comment("Урон взрыва при уничтожении аппарата (удар, сбит, любое падение). По умолчанию 250: между РПГ (80) и танковой миной ТМ-62 (450)")
        defineInRange("explosion_damage", 250.0, 0.0, 10000.0)
    }

    @JvmField
    val EXPLOSION_RADIUS = buildServerConfig {
        comment("Explosion radius, blocks. Default 8: between the RPG (5) and the TM-62 tank mine (13)")
        comment("Радиус взрыва, блоков. По умолчанию 8: между РПГ (5) и танковой миной ТМ-62 (13)")
        defineInRange("explosion_radius", 8.0, 0.0, 50.0)
    }

    @JvmField
    val EXPLOSION_DESTROY_BLOCKS = buildServerConfig {
        comment("Set false to make the explosion damage entities only and keep blocks intact")
        comment("false: взрыв наносит урон только существам и не разрушает блоки")
        define("explosion_destroy_blocks", true)
    }

    @JvmField
    val EXPLOSION_TM62_FACTOR = buildServerConfig {
        comment("Explosion strength as a fraction of the TM-62 anti-tank mine: damage and radius are the TM-62 values (tm_62_explosion_damage / tm_62_explosion_radius, 450 and 13 by default) multiplied by this. Default 0.6 = noticeably weaker than the mine. 1.0 = same as the mine. 0 = use own explosion_damage and explosion_radius above")
        comment("Сила взрыва как доля от противотанковой мины ТМ-62: урон и радиус равны значениям ТМ-62 (tm_62_explosion_damage / tm_62_explosion_radius, по умолчанию 450 и 13), умноженным на это число. По умолчанию 0.6 = заметно слабее мины. 1.0 = как у мины. 0 = свои explosion_damage и explosion_radius выше")
        defineInRange("explosion_tm62_factor", 0.6, 0.0, 3.0)
    }

    @JvmField
    val EXPLOSION_BREAK_SPHERE_RADIUS = buildServerConfig {
        comment("Radius (blocks) of the sphere around the explosion center in which every breakable block is destroyed, however hard (steel, lead, other mods' blocks). Unbreakable blocks (bedrock) stay. 0 = off. Needs explosion_destroy_blocks")
        comment("Радиус (в блоках) шара вокруг центра взрыва, в котором ломаются все разрушаемые блоки, какими бы твёрдыми ни были (сталь, свинец, блоки других модов). Неразрушимые (бедрок) остаются. 0 = выключено. Нужен explosion_destroy_blocks")
        defineInRange("explosion_break_sphere_radius", 3.2, 0.0, 20.0)
    }

    @JvmField
    val EXPLOSION_BREAK_METAL = buildServerConfig {
        comment("true: the explosion also destroys metal blocks (sound type metal, copper or netherite block: iron, lead, steel and other mods' metal blocks) near its center. The base explosion multiplies their resistance by 3 and a drone explosion hardly breaks them. Needs explosion_destroy_blocks")
        comment("true: взрыв дополнительно разрушает металлические блоки (звук металла, меди или незеритового блока: железо, свинец, сталь и металлические блоки других модов) возле центра. Обычный взрыв утраивает их прочность, и взрыв аппарата почти не берёт их. Нужен explosion_destroy_blocks")
        define("explosion_break_metal", true)
    }

    @JvmField
    val EXPLOSION_BREAK_BLOCKS = buildServerConfig {
        comment("Extra blocks the explosion destroys near its center, like metal ones (see explosion_break_metal). Entries: \"modid:*\" = every block of a mod, \"modid:block\" = one block, \"#modid:tag\" = a block tag. Default: every block of Superb Warfare. Empty list = none. The hardness limit explosion_metal_max_hardness applies to them too")
        comment("Дополнительные блоки, которые взрыв разрушает возле центра, как и металлические (см. explosion_break_metal). Записи: \"modid:*\" = все блоки мода, \"modid:block\" = один блок, \"#modid:tag\" = тег блоков. По умолчанию все блоки Superb Warfare. Пустой список = ничего. Порог твёрдости explosion_metal_max_hardness действует и на них")
        defineList("explosion_break_blocks", listOf("superbwarfare:*")) { it is String }
    }

    @JvmField
    val EXPLOSION_METAL_MAX_HARDNESS = buildServerConfig {
        comment("Hardest block (block hardness, as in the block's strength) that the explosion may destroy with explosion_break_metal and explosion_break_blocks. Lead and steel blocks are 5, iron 5, netherite 50, unbreakable blocks are never destroyed. Default 10")
        comment("Самый твёрдый блок (твёрдость блока), который может разрушить взрыв при explosion_break_metal и explosion_break_blocks. Свинцовый и стальной блоки 5, железный 5, незерит 50, неразрушимые блоки не разрушаются никогда. По умолчанию 10")
        defineInRange("explosion_metal_max_hardness", 10.0, 0.0, 100.0).also { pop() }
    }

    @JvmField
    val SIGNAL_LOSS_SECONDS = buildServerConfig {
        push("link")

        comment("NOT USED any more: after the first connection the grace before the link is lost is fixed at 1.5 seconds (no monitor in hand or out of range)")
        comment("БОЛЬШЕ НЕ ИСПОЛЬЗУЕТСЯ: после первого подключения запас до потери связи фиксирован, 1,5 секунды (нет монитора в руке или вне зоны)")
        defineInRange("signal_loss_seconds", 5.0, 0.5, 120.0)
    }

    @JvmField
    val FIRST_CONNECT_SECONDS = buildServerConfig {
        comment("Grace period after launch for the operator to take the monitor and connect for the first time")
        comment("Запас после запуска на первое подключение оператора")
        defineInRange("first_connect_seconds", 10.0, 0.5, 300.0)
    }

    @JvmField
    val MONITOR_EXIT_SECONDS = buildServerConfig {
        comment("Seconds the drone keeps flying on its own after the operator leaves the monitor view; then it falls and explodes. Returning to the monitor resets the timer")
        comment("Сколько секунд аппарат летит сам после выхода оператора из режима монитора; потом падает и взрывается. Возврат в монитор сбрасывает отсчёт")
        defineInRange("monitor_exit_seconds", 5.0, 0.0, 120.0)
    }

    @JvmField
    val CONTROL_RANGE_MULTIPLIER = buildServerConfig {
        comment("Automatic control range as a multiple of the FPV drone range ((view-distance - 1) chunks). 1.0 = same as FPV")
        comment("Автоматическая дальность управления в долях от дальности FPV ((view-distance - 1) чанков). 1.0 = как у FPV")
        defineInRange("control_range_multiplier", 2.5, 1.0, 50.0)
    }

    @JvmField
    val MAX_ALTITUDE = buildServerConfig {
        comment("Maximum flight altitude (Y coordinate, as shown on the HUD). Above it the signal is lost like out of range: the warning shows 20 blocks before, then signal_loss_seconds to descend, then the drone falls. 0 = no limit")
        comment("Максимальная высота полёта (координата Y, как на HUD). Выше неё связь теряется как за пределом дальности: предупреждение за 20 блоков до неё, затем signal_loss_seconds на снижение, затем аппарат падает. 0 = без ограничения")
        defineInRange("max_altitude", 245, 0, 10000)
    }

    @JvmField
    val MAX_CONTROL_RANGE = buildServerConfig {
        comment("Fixed horizontal control range in blocks. 0 = automatic (FPV range times control_range_multiplier, min 48)")
        comment("Фиксированная дальность управления по горизонтали, блоков. 0 = автоматически (дальность FPV на control_range_multiplier, минимум 48)")
        defineInRange("max_control_range", 0, 0, 100000)
    }

    @JvmField
    val CHUNK_STREAMING = buildServerConfig {
        comment("true: while the operator watches the monitor, chunks around the drone are sent to the client")
        comment("true: пока оператор смотрит в монитор, клиенту досылаются чанки вокруг аппарата")
        define("chunk_streaming", true)
    }

    @JvmField
    val ENTITY_STREAMING = buildServerConfig {
        comment("true: while the operator watches the monitor, mobs, other players and vehicles around the drone (within the streamed chunk radius, but not beyond their own tracking range) are sent to the client, and the chunks around the drone keep ticking so that mobs there move. Needs chunk_streaming. false: only entities near the operator are visible")
        comment("true: пока оператор смотрит в монитор, мобы, другие игроки и техника вокруг аппарата (в радиусе досылаемых чанков, но не дальше дальности трекинга своего типа) отправляются клиенту, а чанки вокруг аппарата продолжают тикать, чтобы мобы там двигались. Нужен chunk_streaming. false: видны только существа рядом с оператором")
        define("entity_streaming", true)
    }

    @JvmField
    val STREAMING_CONTROL_RANGE = buildServerConfig {
        comment("Control range in blocks when chunk_streaming is on and max_control_range is 0")
        comment("Дальность управления в блоках при chunk_streaming = true и max_control_range = 0")
        defineInRange("streaming_control_range", 250, 48, 100000)
    }

    @JvmField
    val KEEP_CHUNK_LOADED = buildServerConfig {
        comment("Keep the chunk around the flying drone ticking even beyond simulation distance")
        comment("Удерживать чанк вокруг летящего аппарата тикающим даже за дистанцией симуляции")
        define("keep_chunk_loaded", true).also { pop() }
    }

    @JvmField
    val ENERGY_COST_RATE = buildServerConfig {
        push("fuel")

        comment("Fuel is the vehicle energy, as on the A-10: capacity is MaxEnergy in data/superbwarfare/sbw/vehicles/wing_drone.json (0 = no fuel limit), and every tick the engine burns energy_cost_rate * |power|. The A-10 value is 256, the Wing Drone default is 200. With the default MaxEnergy 460800 a full tank lasts 115 s at 100% power. Out of energy the engine stops and the drone glides (controls still work)")
        comment("Топливо - это энергия техники, как у A-10: ёмкость задаёт MaxEnergy в data/superbwarfare/sbw/vehicles/wing_drone.json (0 = без ограничения), а каждый тик двигатель тратит energy_cost_rate * |тяга|. У A-10 значение 256, у Wing Drone по умолчанию 200. При MaxEnergy 460800 по умолчанию полного бака хватает на 115 с при мощности 100%. Без энергии двигатель глохнет и аппарат планирует (управление работает)")
        defineInRange("energy_cost_rate", 200.0, 0.0, 1000000.0)
    }

    @JvmField
    val START_FULL = buildServerConfig {
        comment("false (default): a drone put on the launcher starts with an empty tank and is charged by right-clicking the launcher with any item that stores energy (battery, battery pack), like the A-10. true: a drone item without saved energy gets a full tank when installed")
        comment("false (по умолчанию): аппарат на пусковой стоит с пустым баком, его заряжают правым кликом по пусковой любым предметом с энергией (батарея, батарейный блок), как A-10. true: аппарат без сохранённой энергии получает полный бак при установке")
        define("drone_starts_full", false).also { pop() }
    }

    @JvmField
    val ENGINE_DAMAGE_LIMIT = buildServerConfig {
        push("damage")

        comment("Damage the engine (tail) must take to be damaged: smoke, coughing, lower top speed. The whole drone has 12 health. 0 = never")
        comment("Сколько урона должен получить двигатель (хвост), чтобы повредиться: дым, кашель, меньше максимальная скорость. Всего у аппарата 12 хп. 0 = никогда")
        defineInRange("engine_node_damage", 3.0, 0.0, 10000.0)
    }

    @JvmField
    val DAMAGED_MAX_SPEED_PERCENT = buildServerConfig {
        comment("Top speed with a damaged engine, percent of the normal top speed (in the non-easy flight modes it limits the throttle). Default 34 = about 33 km/h in easy flight (96 km/h * 0.34). 100 = no loss")
        comment("Максимальная скорость с повреждённым двигателем, процент от обычной (в неупрощённых режимах ограничивает мощность). По умолчанию 34 = около 33 км/ч в упрощённом полёте (96 км/ч * 0.34). 100 = без потери")
        defineInRange("damaged_speed_limit_percent", 34, 20, 100)
    }

    @JvmField
    val WING_DAMAGE_LIMIT = buildServerConfig {
        comment("Damage one wing must take to be damaged: weaker controls and a pull towards that wing. 0 = never")
        comment("Сколько урона должно получить одно крыло, чтобы повредиться: слабее управление и увод в сторону этого крыла. 0 = никогда")
        defineInRange("wing_node_damage", 3.0, 0.0, 10000.0)
    }

    @JvmField
    val AILERON_DAMAGE_LIMIT = buildServerConfig {
        comment("Damage the ailerons (trailing edge of the wings) must take to break: the drone loses control and falls. 0 = never")
        comment("Сколько урона должны получить элероны, чтобы отказать: аппарат теряет управление и падает. 0 = никогда")
        defineInRange("aileron_node_damage", 1.0, 0.0, 10000.0)
    }

    @JvmField
    val ANTENNA_DAMAGE_LIMIT = buildServerConfig {
        comment("Damage the antenna (middle of the fuselage) must take to be damaged: shorter control range and static on the picture. 0 = never")
        comment("Сколько урона должна получить антенна (середина фюзеляжа), чтобы повредиться: меньше радиус связи и помехи на картинке. 0 = никогда")
        defineInRange("antenna_node_damage", 2.0, 0.0, 10000.0)
    }

    @JvmField
    val DAMAGED_ANTENNA_RANGE_PERCENT = buildServerConfig {
        comment("Control range with a damaged antenna, percent of the normal range. A drone already farther than that keeps the link but cannot fly any farther. 100 = no loss")
        comment("Радиус связи с повреждённой антенной, процент от обычного. Аппарат, уже улетевший дальше, связь не теряет, но лететь дальше не может. 100 = без потери")
        defineInRange("damaged_antenna_range_percent", 40, 5, 100)
    }

    @JvmField
    val CAMERA_NOISE_LIMIT = buildServerConfig {
        comment("Damage the camera (under the nose) must take before the picture gets noisy. 0 = never")
        comment("Сколько урона должна получить камера (под носом), чтобы картинка пошла рябью. 0 = никогда")
        defineInRange("camera_noise_node_damage", 2.0, 0.0, 10000.0)
    }

    @JvmField
    val CAMERA_DEAD_LIMIT = buildServerConfig {
        comment("Damage the camera must take before the screen goes black (instruments stay). 0 = never")
        comment("Сколько урона должна получить камера, чтобы экран стал чёрным (приборы остаются). 0 = никогда")
        defineInRange("camera_dead_node_damage", 4.0, 0.0, 10000.0)
    }

    @JvmField
    val DAMAGED_CONTROLS_AUTHORITY_PERCENT = buildServerConfig {
        comment("How much of the normal control authority is left with damaged control surfaces (pitch and roll commands are scaled by this percent). 100 = no loss")
        comment("Сколько обычной силы управления остаётся с повреждёнными рулями (команды тангажа и крена умножаются на этот процент). 100 = без потери")
        defineInRange("damaged_controls_authority_percent", 50, 10, 100)
    }

    @JvmField
    val DAMAGED_CONTROLS_DRIFT_PERCENT = buildServerConfig {
        comment("Constant roll command added with damaged control surfaces, percent of full roll: the drone slowly pulls to one side (towards the damaged wing). 0 = no drift")
        comment("Постоянная команда крена с повреждёнными рулями, процент от полного: аппарат понемногу уводит в одну сторону (в сторону повреждённого крыла). 0 = без увода")
        defineInRange("damaged_controls_drift_percent", 22, 0, 50)
    }

    @JvmField
    val DAMAGED_CONTROLS_KICK_PERCENT = buildServerConfig {
        comment("Initial roll pull at the moment the control surfaces get damaged, percent of full roll: the drone banks towards the damaged wing, then it fades to the constant drift above in about 3-5 s. Keep it below damaged_controls_authority_percent so the pilot can still level out. 0 = no initial pull")
        comment("Начальный увод в момент повреждения рулей, процент от полного крена: аппарат заметно кренится в сторону повреждённого крыла, затем увод за 3-5 с спадает до постоянного (см. выше). Держи ниже damaged_controls_authority_percent, чтобы оператор мог выровнять. 0 = без начального увода")
        defineInRange("damaged_controls_kick_percent", 90, 0, 100)
    }

    @JvmField
    val LOW_POWER_PERCENT = buildServerConfig {
        comment("Low power system: when the throttle is below this percent the HUD shows LOW ENGINE POWER and, if it is not raised in time (low_power_fall_seconds), the drone loses thrust and falls like a shot-up one. It is also the throttle at which easy flight gives its minimum speed (41 km/h; 96 km/h at 100%). Not used with an empty tank (the drone glides as before). 0 = system off")
        comment("Система низкой мощности: когда мощность ниже этого процента, на HUD пишется НИЗКАЯ МОЩНОСТЬ и, если её не поднять вовремя (low_power_fall_seconds), аппарат теряет тягу и падает как подбитый. Это же мощность, при которой упрощённый полёт даёт минимальную скорость (41 км/ч; 96 км/ч при 100%). При пустом баке не действует (аппарат планирует как раньше). 0 = система выключена")
        defineInRange("low_power_percent", 10, 0, 50)
    }

    @JvmField
    val LOW_POWER_FALL_SECONDS = buildServerConfig {
        comment("Seconds the throttle may stay below low_power_percent before the drone falls. Raising the throttle back in time cancels it")
        comment("Сколько секунд мощность может быть ниже low_power_percent, прежде чем аппарат упадёт. Если вовремя поднять мощность, падение отменяется")
        defineInRange("low_power_fall_seconds", 2.0, 0.0, 30.0)
    }

    @JvmField
    val OVERHEAT_POWER_PERCENT = buildServerConfig {
        comment("Throttle above this percent heats the engine. 100 = no overheating")
        comment("Мощность выше этого процента греет двигатель. 100 = перегрева нет")
        defineInRange("overheat_power_percent", 80, 20, 100)
    }

    @JvmField
    val OVERHEAT_SECONDS = buildServerConfig {
        comment("Seconds at 100% throttle until the engine overheats (longer at lower throttle: with the 80% limit, 4/3 as long at 90% and almost twice as long just above the limit)")
        comment("Сколько секунд на 100% мощности до перегрева (на меньшей мощности дольше: при пороге 80% на 90% в 4/3 раза, сразу над порогом почти вдвое)")
        defineInRange("overheat_seconds", 15.0, 3.0, 600.0)
    }

    @JvmField
    val OVERHEATED_POWER_PERCENT = buildServerConfig {
        comment("Throttle limit while the engine is overheated (never above overheat_power_percent)")
        comment("Предел мощности при перегреве (не выше overheat_power_percent)")
        defineInRange("overheated_power_percent", 60, 15, 100)
    }

    @JvmField
    val HIT_LAG_EXTRA_TICKS = buildServerConfig {
        comment("Lag compensation for bullets hitting the drone: besides the shooter's ping, the hitbox is moved back by this many ticks (1 tick = 0.05 s), which is the delay of the drone picture on the shooter's screen (entity interpolation). If shots go behind the drone, increase it; if they go ahead of it, decrease it. 0 = only the ping")
        comment("Компенсация задержки для пуль, попадающих по аппарату: кроме пинга стрелка хитбокс отодвигается назад на столько тиков (1 тик = 0,05 с) - это запаздывание картинки аппарата на экране стрелка (интерполяция сущности). Если выстрелы уходят позади аппарата, увеличьте; если впереди - уменьшите. 0 = только пинг")
        defineInRange("hit_lag_extra_ticks", 3.0, 0.0, 10.0)
    }

    @JvmField
    val SHOT_UP_HEALTH_PERCENT = buildServerConfig {
        comment("Below this percent of MaxHealth the drone is shot up (the A-10 'hit' branch, used here also for signal loss): controls are off, the nose drops, it tumbles and falls trailing smoke, the operator still watches the camera. 0 = only the explosion at zero health")
        comment("Ниже этого процента от MaxHealth аппарат подбит (ветка «подбит» A-10, она же при потере связи): управление выключено, нос уходит вниз, аппарат кувыркается и падает с дымом, оператор ещё видит камеру. 0 = только взрыв при нулевом здоровье")
        defineInRange("shot_up_health_percent", 10, 0, 100).also { pop(); pop() }
    }
}
