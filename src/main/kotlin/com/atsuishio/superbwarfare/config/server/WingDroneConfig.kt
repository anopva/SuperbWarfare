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
    val ROLL_SPEED = buildServerConfig {
        comment("Roll rate multiplier (A-10 RollSpeed)")
        comment("Множитель скорости крена (RollSpeed у A-10)")
        defineInRange("roll_rate", 1.0, 0.1, 5.0)
    }

    @JvmField
    val LIFT_SPEED = buildServerConfig {
        comment("Lift multiplier (A-10 LiftSpeed)")
        comment("Множитель подъёмной силы (LiftSpeed у A-10)")
        defineInRange("lift_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val SPEED_RATE = buildServerConfig {
        comment("Thrust multiplier (A-10 SpeedRate). Raises cruise speed together with the world speed")
        comment("Множитель тяги (SpeedRate у A-10). Поднимает крейсерскую скорость вместе со скоростью в мире")
        defineInRange("speed_rate", 1.0, 0.1, 5.0)
    }

    @JvmField
    val RESISTANCE = buildServerConfig {
        comment("Air resistance multiplier (A-10 Resistance)")
        comment("Множитель сопротивления воздуха (Resistance у A-10)")
        defineInRange("resistance", 1.0, 0.1, 5.0)
    }

    @JvmField
    val AERO_LIFT = buildServerConfig {
        comment("true: wing aerodynamics - lift grows with angle of attack and speed squared, pitch works through lift, turns come from bank, stall speed rises with load factor. Uses lift_speed, pitch_speed, speed_rate, resistance, roll_rate, stall_angle; coordinated_turn, realistic_turn_rate, induced_drag, glide_assist, quadratic_lift, yaw_speed act only when false. false: previous flight model")
        comment("true: аэродинамика крыла - подъёмная сила растёт с углом атаки и квадратом скорости, тангаж работает через подъёмную силу, разворот идёт от крена, скорость срыва растёт с перегрузкой. Действуют lift_speed, pitch_speed, speed_rate, resistance, roll_rate, stall_angle; coordinated_turn, realistic_turn_rate, induced_drag, glide_assist, quadratic_lift, yaw_speed работают только при false. false: прежняя модель полёта")
        define("aero_lift", true)
    }

    @JvmField
    val EASY_FLIGHT = buildServerConfig {
        comment("true: simplified controls. No stall, altitude is held when the stick is released, the drone levels itself, fuel burns 1.5 times faster. Overrides aero_lift")
        comment("true: упрощённое управление. Нет срыва, при отпущенной ручке держится высота, аппарат сам выравнивается, топливо расходуется в 1,5 раза быстрее. Важнее aero_lift")
        define("easy_flight", true)
    }

    @JvmField
    val COORDINATED_TURN = buildServerConfig {
        comment("true: heading rate comes from the real bank angle, w = g*tan(bank)/V (load factor capped at 3), the drone holds altitude through the turn; A/D and mouse only roll. false: previous behaviour, keys yaw the drone directly (see realistic_turn_rate)")
        comment("true: скорость разворота считается по реальному крену, w = g*tg(крен)/V (перегрузка не больше 3), в вираже аппарат держит высоту; A/D и мышь только кренят. false: прежнее поведение, клавиши сами поворачивают курс (см. realistic_turn_rate)")
        define("coordinated_turn", true)
    }

    @JvmField
    val REALISTIC_TURN_RATE = buildServerConfig {
        comment("Used only when coordinated_turn = false. true: turn rate falls as speed rises (real physics: w = g*tan(bank)/V, radius grows as V^2), 1.0x at cruise speed, clamped to 0.6x..1.6x. false: the original A-10 behaviour, where turn rate grows with speed")
        comment("Действует только при coordinated_turn = false. true: скорость разворота падает с ростом скорости (реальная физика: w = g*tan(крен)/V, радиус растёт как V^2), 1.0x на крейсерской скорости, ограничено 0.6x..1.6x. false: прежнее поведение A-10, где скорость разворота растёт со скоростью")
        define("realistic_turn_rate", true)
    }

    @JvmField
    val INDUCED_DRAG = buildServerConfig {
        comment("Induced drag in banked turns: extra drag per tick = induced_drag * (n^2 - 1), n = 1/cos(bank), bank capped at 65 degrees. At cruise power the drone settles near 2.2 (45 degree bank) and 1.9 (60 degree bank) instead of 2.4 in level flight (plane units). 0 = off")
        comment("Индуктивное сопротивление в виражах: добавка к сопротивлению за тик = induced_drag * (n^2 - 1), n = 1/cos(крен), крен ограничен 65 градусами. На крейсерской мощности аппарат в вираже 45 градусов держит около 2.2, при 60 градусах около 1.9 вместо 2.4 в прямом полёте (единицы самолёта). 0 = выключено")
        defineInRange("induced_drag", 0.002, 0.0, 0.02)
    }

    @JvmField
    val GLIDE_ASSIST = buildServerConfig {
        comment("true: with the throttle near zero (or out of fuel) the drone glides like a real small wing: about 7 blocks forward per block of height lost instead of about 1, sink about 1.8 blocks/s. Fades out above 15% throttle. false: the original A-10 behaviour, which sinks almost like a stone without thrust")
        comment("true: при тяге около нуля (или без топлива) аппарат планирует как реальное малое крыло: около 7 блоков вперёд на блок потерянной высоты вместо примерно 1, снижение около 1,8 блока/с. Плавно выключается выше 15% тяги. false: прежнее поведение A-10, без тяги аппарат почти камнем идёт вниз")
        define("glide_assist", true)
    }

    @JvmField
    val QUADRATIC_LIFT = buildServerConfig {
        comment("true: lift grows with the square of speed (real wing, L = 1/2 rho V^2 S Cl), equal to the old value at cruise speed (about 60% power). Slow flight sinks and stalls sooner, low throttle loses altitude (about -3 blocks/s at 40%), full throttle climbs (about +2.6 blocks/s). false: the original A-10 linear lift")
        comment("true: подъёмная сила растёт с квадратом скорости (реальное крыло, L = 1/2 rho V^2 S Cl), на крейсерской скорости (около 60% тяги) равна прежней. На малой скорости аппарат проседает и срывается раньше, на малой тяге теряет высоту (около -3 блоков/с на 40%), на полной набирает (около +2,6 блока/с). false: прежняя линейная подъёмная сила A-10")
        define("quadratic_lift", true)
    }

    @JvmField
    val STALL_ANGLE = buildServerConfig {
        comment("Aerodynamic stall: critical angle of attack in degrees (angle between the nose and the velocity vector). Beyond it lift drops to 35% over the next 8 degrees, the nose drops, a banked wing drops further and drag grows; easing the stick lets the drone recover. Real small wings stall at about 15-20. Lower = stalls easier, 0 = stall off")
        comment("Аэродинамический срыв: критический угол атаки в градусах (угол между носом и вектором скорости). За ним подъёмная сила за следующие 8 градусов падает до 35%, нос опускается, накренённое крыло заваливается и растёт сопротивление; если отпустить ручку, аппарат выходит из срыва. У реальных малых крыльев срыв около 15-20. Меньше = срывается легче, 0 = срыв выключен")
        defineInRange("stall_angle", 20.0, 0.0, 60.0)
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
    val EXPLOSION_BREAK_CUBE = buildServerConfig {
        comment("true: every breakable block in the 5x5x5 cube around the explosion center is destroyed with drops, however hard (steel, lead, other mods' blocks), like the TM-62 mine. Unbreakable blocks (bedrock) stay. Needs explosion_destroy_blocks")
        comment("true: все разрушаемые блоки в кубе 5x5x5 вокруг центра взрыва ломаются с выпадением предметов, какими бы твёрдыми ни были (сталь, свинец, блоки других модов), как у мины ТМ-62. Неразрушимые (бедрок) остаются. Нужен explosion_destroy_blocks")
        define("explosion_break_cube", true)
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

        comment("Seconds without the monitor in hand (or out of range) before the link is lost for good")
        comment("Сколько секунд без монитора в руке (или вне зоны) до окончательной потери связи")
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
        defineInRange("max_altitude", 220, 0, 10000)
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
    val ENGINE_DAMAGE_HEALTH = buildServerConfig {
        push("damage")

        comment("The engine is damaged when the drone has this much health left or less (MaxHealth is 12): smoke and fire from the engine, lower top speed. 0 = never")
        comment("Двигатель повреждён, когда у аппарата остаётся столько хп или меньше (всего 12): дым и огонь из двигателя, меньше максимальная скорость. 0 = никогда")
        defineInRange("engine_damage_health", 4.0, 0.0, 10000.0)
    }

    @JvmField
    val DAMAGED_MAX_SPEED_PERCENT = buildServerConfig {
        comment("Top speed with a damaged engine, percent of the normal top speed (in the non-easy flight modes it limits the throttle). Default 34 = about 38 km/h in easy flight (113 km/h * 0.34). 100 = no loss")
        comment("Максимальная скорость с повреждённым двигателем, процент от обычной (в неупрощённых режимах ограничивает мощность). По умолчанию 34 = около 38 км/ч в упрощённом полёте (113 км/ч * 0.34). 100 = без потери")
        defineInRange("damaged_speed_limit_percent", 34, 20, 100)
    }

    @JvmField
    val CONTROLS_DAMAGE_HEALTH = buildServerConfig {
        comment("The control surfaces are damaged when the drone has this much health left or less (MaxHealth is 12): it answers the controls weaker and drifts to one side, but keeps flying. Higher than engine_damage_health, so the controls go first. 0 = never")
        comment("Рули повреждены, когда у аппарата остаётся столько хп или меньше (всего 12): он слабее слушается управления и уводит в сторону, но летит. Выше engine_damage_health, поэтому рули страдают раньше двигателя. 0 = никогда")
        defineInRange("controls_damage_health", 5.0, 0.0, 10000.0)
    }

    @JvmField
    val DAMAGED_CONTROLS_AUTHORITY_PERCENT = buildServerConfig {
        comment("How much of the normal control authority is left with damaged control surfaces (pitch and roll commands are scaled by this percent). 100 = no loss")
        comment("Сколько обычной силы управления остаётся с повреждёнными рулями (команды тангажа и крена умножаются на этот процент). 100 = без потери")
        defineInRange("damaged_controls_authority_percent", 50, 10, 100)
    }

    @JvmField
    val DAMAGED_CONTROLS_DRIFT_PERCENT = buildServerConfig {
        comment("Constant roll command added with damaged control surfaces, percent of full roll: the drone slowly pulls to one side (the side is random per drone). 0 = no drift")
        comment("Постоянная команда крена с повреждёнными рулями, процент от полного: аппарат понемногу уводит в одну сторону (сторона случайная для каждого аппарата). 0 = без увода")
        defineInRange("damaged_controls_drift_percent", 22, 0, 50)
    }

    @JvmField
    val DAMAGED_CONTROLS_KICK_PERCENT = buildServerConfig {
        comment("Initial roll pull at the moment the control surfaces get damaged, percent of full roll: the drone banks to a random side, then it fades to the constant drift above in about 3-5 s. Keep it below damaged_controls_authority_percent so the pilot can still level out. 0 = no initial pull")
        comment("Начальный увод в момент повреждения рулей, процент от полного крена: аппарат заметно кренится в случайную сторону, затем увод за 3-5 с спадает до постоянного (см. выше). Держи ниже damaged_controls_authority_percent, чтобы оператор мог выровнять. 0 = без начального увода")
        defineInRange("damaged_controls_kick_percent", 90, 0, 100)
    }

    @JvmField
    val LOW_POWER_PERCENT = buildServerConfig {
        comment("Low power system: when the throttle is below this percent the HUD shows LOW ENGINE POWER and, if it is not raised in time (low_power_fall_seconds), the drone loses thrust and falls like a shot-up one. It is also the throttle at which easy flight gives its minimum speed (34 km/h; 113 km/h at 100%). Not used with an empty tank (the drone glides as before). 0 = system off")
        comment("Система низкой мощности: когда мощность ниже этого процента, на HUD пишется НИЗКАЯ МОЩНОСТЬ и, если её не поднять вовремя (low_power_fall_seconds), аппарат теряет тягу и падает как подбитый. Это же мощность, при которой упрощённый полёт даёт минимальную скорость (34 км/ч; 113 км/ч при 100%). При пустом баке не действует (аппарат планирует как раньше). 0 = система выключена")
        defineInRange("low_power_percent", 10, 0, 50)
    }

    @JvmField
    val LOW_POWER_FALL_SECONDS = buildServerConfig {
        comment("Seconds the throttle may stay below low_power_percent before the drone falls. Raising the throttle back in time cancels it")
        comment("Сколько секунд мощность может быть ниже low_power_percent, прежде чем аппарат упадёт. Если вовремя поднять мощность, падение отменяется")
        defineInRange("low_power_fall_seconds", 2.0, 0.0, 30.0)
    }

    @JvmField
    val SHOT_UP_HEALTH_PERCENT = buildServerConfig {
        comment("Below this percent of MaxHealth the drone is shot up (the A-10 'hit' branch, used here also for signal loss): controls are off, the nose drops, it tumbles and falls trailing smoke, the operator still watches the camera. 0 = only the explosion at zero health")
        comment("Ниже этого процента от MaxHealth аппарат подбит (ветка «подбит» A-10, она же при потере связи): управление выключено, нос уходит вниз, аппарат кувыркается и падает с дымом, оператор ещё видит камеру. 0 = только взрыв при нулевом здоровье")
        defineInRange("shot_up_health_percent", 10, 0, 100).also { pop(); pop() }
    }
}
