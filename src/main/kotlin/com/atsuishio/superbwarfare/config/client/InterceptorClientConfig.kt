package com.atsuishio.superbwarfare.config.client

import com.atsuishio.superbwarfare.config.buildClientConfig

object InterceptorClientConfig {
    val MOTION = buildClientConfig {
        push("interceptor")
        comment("Additional hand motion and launch kick. 0 disables both.")
        defineInRange("motion", 1.0, 0.0, 1.0)
    }
    val WALL = buildClientConfig { define("lower_near_wall", true) }
    val BLUR = buildClientConfig { define("rotor_blur", true) }
    val PARTICLES = buildClientConfig { define("extra_particles", true) }
    val FLYBY = buildClientConfig { define("flyby_sound", true) }
    val RESULTS = buildClientConfig { define("flight_results", true).also { pop() } }
}
