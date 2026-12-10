package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг «Wing Drone» (файл superbwarfare-server.toml, секция wing_drone).
 * Значения читаются в момент использования, поэтому изменения подхватываются после перезагрузки конфига
 * без пересборки мода. Ссылка на этот объект должна стоять в списке ServerConfig, иначе значения не создадутся.
 */
object WingDroneConfig {
    @JvmField
    val MAX_SPEED = buildServerConfig {
        push("wing_drone")
        push("flight")

        comment("Max flight speed in blocks per tick (1.0 = 20 m/s, FPV drone is about 0.5)")
        comment("Максимальная скорость полёта, блоков в тик (1.0 = 20 м/с, у FPV около 0.5)")
        defineInRange("max_speed", 1.0, 0.1, 3.0)
    }

    @JvmField
    val BASE_SPEED = buildServerConfig {
        comment("Speed right after leaving the rail, blocks per tick")
        comment("Скорость сразу после схода с рельсы, блоков в тик")
        defineInRange("base_speed", 0.4, 0.05, 3.0)
    }

    @JvmField
    val ENGINE_STALL_CHANCE = buildServerConfig {
        comment("Chance per second that the engine of a flying drone stalls and restarts a few seconds later (0 = never)")
        comment("Шанс в секунду, что двигатель летящего аппарата заглохнет и через несколько секунд заведётся снова (0 = никогда)")
        defineInRange("engine_stall_chance_per_second", 0.02, 0.0, 1.0)
    }

    @JvmField
    val SPEED_RAMP_TICKS = buildServerConfig {
        comment("Ticks needed to accelerate from base speed to max speed")
        comment("За сколько тиков скорость вырастает от начальной до максимальной")
        defineInRange("speed_ramp_ticks", 48, 1, 1200).also { pop() }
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
    val MAX_HEALTH = buildServerConfig {
        push("durability")

        comment("Wing Drone health (FPV drone has 5). The drone detonates when it reaches 0")
        comment("Здоровье Wing Drone (у FPV 5). При нуле аппарат взрывается")
        defineInRange("max_health", 10.0, 1.0, 1000.0)
    }

    @JvmField
    val LAUNCHER_MAX_HEALTH = buildServerConfig {
        comment("Wing Drone Launcher health. Any damage except the crowbar (which dismantles it) reduces it")
        comment("Здоровье пусковой «Wing Drone». Любой урон, кроме лома (он её разбирает), отнимает здоровье")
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
    val MAX_CONTROL_RANGE = buildServerConfig {
        comment("Hard cap of the horizontal control range in blocks. 0 = automatic (from server view distance, min 48)")
        comment("Жёсткий предел дальности управления по горизонтали, блоков. 0 = автоматически (по view-distance сервера, минимум 48)")
        defineInRange("max_control_range", 0, 0, 100000)
    }

    @JvmField
    val KEEP_CHUNK_LOADED = buildServerConfig {
        comment("Keep the chunk around the flying drone ticking even beyond simulation distance")
        comment("Удерживать чанк вокруг летящего аппарата тикающим даже за дистанцией симуляции")
        define("keep_chunk_loaded", true).also { pop(); pop() }
    }
}
