package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг дрона-перехватчика (файл superbwarfare-server.toml, секция interceptor).
 * Значения читаются в момент использования. Ссылка на этот объект должна стоять в списке ServerConfig,
 * иначе значения не создадутся.
 */
object InterceptorConfig {
    @JvmField
    val MAX_HEALTH = buildServerConfig {
        push("interceptor")

        comment("Interceptor drone health: how much damage it takes to shoot it down")
        comment("Здоровье дрона-перехватчика: сколько урона нужно, чтобы его сбить")
        defineInRange("max_health", 10.0, 1.0, 1000.0)
    }

    @JvmField
    val SEARCH_RADIUS_H = buildServerConfig {
        comment("Target search radius along X and Z, blocks")
        comment("Радиус поиска цели по длине и ширине, блоки")
        defineInRange("search_radius_horizontal", 50.0, 5.0, 256.0)
    }

    @JvmField
    val SEARCH_RADIUS_V = buildServerConfig {
        comment("Target search radius up and down, blocks. Large values make the server scan a bigger area")
        comment("Радиус поиска цели вверх и вниз, блоки. Большие значения заставляют сервер сканировать больше пространства")
        comment("Also sets climb height above launch, limited by the world ceiling")
        defineInRange("search_radius_vertical", 100.0, 5.0, 320.0)
    }

    @JvmField
    val SEARCH_TIMEOUT = buildServerConfig {
        comment("Search ticks without a target after climbing before the motor dies and the drone falls (20 ticks = 1 s)")
        comment("Тиков поиска без цели после набора высоты, после чего мотор глохнет и дрон падает (20 тиков = 1 с)")
        defineInRange("search_timeout_ticks", 100, 20, 1200)
    }

    @JvmField
    val SEARCH_INTERVAL = buildServerConfig {
        comment("How often the drone scans for targets while it has none, in ticks. Higher = less server load, slower reaction")
        comment("Как часто дрон ищет цель, пока её нет, в тиках. Больше — меньше нагрузка на сервер, но медленнее реакция")
        defineInRange("search_interval_ticks", 4, 1, 20)
    }

    @JvmField
    val CRUISE_SPEED = buildServerConfig {
        comment("Maximum flight speed, blocks per tick")
        comment("Максимальная скорость полёта, блоков за тик")
        defineInRange("cruise_speed", 2.5, 0.5, 5.0)
    }

    @JvmField
    val MAX_TURN_DEG = buildServerConfig {
        comment("Maximum turn rate while homing, degrees per tick")
        comment("Максимальный поворот при наведении, градусов за тик")
        defineInRange("max_turn_deg", 14.0, 5.0, 45.0)
    }

    @JvmField
    val MAX_ACTIVE_PER_PLAYER = buildServerConfig {
        comment("Maximum interceptor drones in flight per player at the same time (0 = unlimited)")
        comment("Максимум одновременно летящих дронов-перехватчиков у одного игрока (0 — без ограничения)")
        defineInRange("max_active_per_player", 3, 0, 64)
    }

    @JvmField
    val EXPLOSION_DAMAGE = buildServerConfig {
        comment("Explosion damage of the interceptor drone (default matches the M67 grenade)")
        comment("Урон взрыва дрона-перехватчика (по умолчанию как у гранаты M67)")
        defineInRange("explosion_damage", 120, 1, 10000000)
    }

    @JvmField
    val EXPLOSION_RADIUS = buildServerConfig {
        comment("Explosion radius of the interceptor drone, blocks (default matches the M67 grenade)")
        comment("Радиус взрыва дрона-перехватчика, блоки (по умолчанию как у гранаты M67)")
        defineInRange("explosion_radius", 6, 1, 50).also { pop() }
    }
}
