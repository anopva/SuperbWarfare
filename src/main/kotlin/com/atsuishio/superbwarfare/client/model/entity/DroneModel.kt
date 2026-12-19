package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity

class DroneModel : VehicleModel<DroneEntity>() {
    override fun collectTransform(boneName: String): TransformContext<DroneEntity>? {
        return when (boneName) {
            "wingFL", "wingFR", "wingBL", "wingBR" -> TransformContext { bone, drone, state ->
                val now = drone.level().gameTime
                val phase = (now % 1024L).toFloat() + state.partialTick
                // Integrate a linear deceleration over ten ticks, preserving the initial phase.
                val angle = when {
                    !drone.disabledByNet -> phase
                    !drone.rotorBraking -> 0f
                    else -> {
                        val startTick = drone.rotorStart
                        val elapsed = ((now.toInt() - startTick) + state.partialTick).coerceIn(0f, 10f)
                        val start = startTick and 1023
                        start.toFloat() + elapsed - elapsed * elapsed / 20f
                    }
                }
                bone.rotY = angle * (680f * 2f * kotlin.math.PI.toFloat() / 1024f)
            }

            else -> super.collectTransform(boneName)
        }
    }
}
