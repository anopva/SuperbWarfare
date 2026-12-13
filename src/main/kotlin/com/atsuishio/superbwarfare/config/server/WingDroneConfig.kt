package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг «Wing Drone» (файл superbwarfare-server.toml, секция wing_drone).
 * Значения читаются в момент использования, поэтому изменения подхватываются после перезагрузки конфига
 * без пересборки мода. Ссылка на этот объект должна стоять в списке ServerConfig, иначе значения не создадутся.
 */
object WingDroneConfig {
    @JvmField
    val SPEED_SCALE = buildServerConfig {
        push("wing_drone")
        push("flight")

        comment("World speed as a fraction of A-10 flight speeds. The flight model is the A-10 one (same formulas), only the movement through the world is scaled: 1.0 = A-10 speed (about 2.9 blocks per tick), 0.4 = about 1.16")
        comment("Скорость в мире как доля от скоростей A-10. Модель полёта та же, что у A-10 (те же формулы), масштабируется только перемещение в мире: 1.0 = скорость A-10 (около 2.9 блока в тик), 0.4 = около 1.16")
        defineInRange("world_speed_scale", 0.4, 0.02, 1.0)
    }

    @JvmField
    val INCREMENT = buildServerConfig {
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

        comment("Explosion damage on impact")
        comment("Урон взрыва при ударе")
        defineInRange("explosion_damage", 80.0, 0.0, 10000.0)
    }

    @JvmField
    val EXPLOSION_RADIUS = buildServerConfig {
        comment("Explosion radius on impact, blocks")
        comment("Радиус взрыва при ударе, блоков")
        defineInRange("explosion_radius", 5.0, 0.0, 50.0)
    }

    @JvmField
    val EXPLOSION_DESTROY_BLOCKS = buildServerConfig {
        comment("Set false to make the explosion damage entities only and keep blocks intact")
        comment("false: взрыв наносит урон только существам и не разрушает блоки")
        define("explosion_destroy_blocks", true).also { pop() }
    }

    @JvmField
    val LAUNCHER_MAX_HEALTH = buildServerConfig {
        push("durability")

        comment("Wing Drone Launcher health. Any damage, including bare hands, reduces it; at 0 it breaks like the mortar and drops its item, and a drone on the rail explodes. The crowbar dismantles it safely instead")
        comment("Здоровье пусковой «Wing Drone». Любой урон, в том числе руками, отнимает здоровье; при нуле она ломается как миномёт и выпадает предметом, а аппарат на рельсе взрывается. Лом разбирает её безопасно")
        defineInRange("launcher_max_health", 40.0, 1.0, 1000.0).also { pop() }
    }

    @JvmField
    val SIGNAL_LOSS_SECONDS = buildServerConfig {
        push("link")

        comment("Seconds without the monitor in hand (or out of range) before the link is lost for good")
        comment("Сколько секунд без монитора в руке (или вне зоны) до окончательной потери связи")
        defineInRange("signal_loss_seconds", 3.0, 0.5, 120.0)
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

        comment("Fuel is the vehicle energy, as on the A-10: capacity is MaxEnergy in data/superbwarfare/sbw/vehicles/wing_drone.json (0 = no fuel limit), and every tick the engine burns energy_cost_rate * |power|. The A-10 value is 256. With the default MaxEnergy 460800 a full tank lasts 90 s at 100% power. Out of energy the engine stops and the drone glides (controls still work)")
        comment("Топливо - это энергия техники, как у A-10: ёмкость задаёт MaxEnergy в data/superbwarfare/sbw/vehicles/wing_drone.json (0 = без ограничения), а каждый тик двигатель тратит energy_cost_rate * |тяга|. У A-10 значение 256. При MaxEnergy 460800 по умолчанию полного бака хватает на 90 с при мощности 100%. Без энергии двигатель глохнет и аппарат планирует (управление работает)")
        defineInRange("energy_cost_rate", 256.0, 0.0, 1000000.0)
    }

    @JvmField
    val START_FULL = buildServerConfig {
        comment("false (default): a drone put on the launcher starts with an empty tank and is charged by right-clicking the launcher with any item that stores energy (battery, battery pack), like the A-10. true: a drone item without saved energy gets a full tank when installed")
        comment("false (по умолчанию): аппарат на пусковой стоит с пустым баком, его заряжают правым кликом по пусковой любым предметом с энергией (батарея, батарейный блок), как A-10. true: аппарат без сохранённой энергии получает полный бак при установке")
        define("drone_starts_full", false).also { pop() }
    }

    @JvmField
    val ENGINE_DAMAGE_HEALTH_PERCENT = buildServerConfig {
        push("damage")

        comment("Engine damage instead of instant death, as on the A-10 (damaged main engine: power *= 0.96 every tick, smoke). When the drone health falls to this percent of MaxHealth the engine is damaged: it smokes and loses thrust, the throttle bleeds off every tick (see damaged_engine_thrust_decay). 0 = never")
        comment("Повреждение двигателя вместо мгновенной смерти, как у A-10 (повреждённый двигатель: power *= 0.96 каждый тик, дым). Когда здоровье аппарата падает до этого процента от MaxHealth, двигатель повреждён: дымит и теряет тягу, рычаг мощности сходит на нет каждый тик (см. damaged_engine_thrust_decay). 0 = никогда")
        defineInRange("engine_damage_health_percent", 50, 0, 100)
    }

    @JvmField
    val DAMAGED_ENGINE_THRUST_DECAY = buildServerConfig {
        comment("Throttle multiplier applied every tick while the engine is damaged. The A-10 uses 0.96. With the climb key held the throttle levels off near 0.006 * increment / (1 - decay): 0.985 = about 40%, 0.96 = about 15%, 1.0 = no loss")
        comment("Множитель мощности каждый тик при повреждённом двигателе. У A-10 0.96. При зажатой клавише набора мощность устанавливается около 0.006 * increment / (1 - значение): 0.985 = около 40%, 0.96 = около 15%, 1.0 = без потери")
        defineInRange("damaged_engine_thrust_decay", 0.985, 0.8, 1.0)
    }

    @JvmField
    val SHOT_UP_HEALTH_PERCENT = buildServerConfig {
        comment("Below this percent of MaxHealth the drone is shot up (the A-10 'hit' branch, used here also for signal loss): controls are off, the nose drops, it tumbles and falls trailing smoke, the operator still watches the camera. 0 = only the explosion at zero health")
        comment("Ниже этого процента от MaxHealth аппарат подбит (ветка «подбит» A-10, она же при потере связи): управление выключено, нос уходит вниз, аппарат кувыркается и падает с дымом, оператор ещё видит камеру. 0 = только взрыв при нулевом здоровье")
        defineInRange("shot_up_health_percent", 10, 0, 100).also { pop(); pop() }
    }
}
