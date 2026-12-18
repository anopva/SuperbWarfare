package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.InterceptorClientConfig as Options
import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.core.particles.ItemParticleOption
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundSource
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

object InterceptorEffects {
    private var lastSound = Long.MIN_VALUE

    fun pass(d: InterceptorDroneEntity) {
        if (d.isRemoved || d.isOutOfFuel || d.tickCount < 15 || !Options.FLYBY.get()) return
        val level = mc.level ?: return
        val now = level.gameTime
        if (lastSound != Long.MIN_VALUE && now - lastSound in 0L..20L) return
        val camera = mc.gameRenderer.mainCamera.position
        if (d.distanceToSqr(camera) > 144.0) return
        val v = d.deltaMovement
        val speed = v.lengthSqr()
        if (speed < 1.0) return
        val offset = camera.subtract(d.position())
        val lead = offset.dot(v) / speed
        if (lead !in 3.0..4.0 || offset.lengthSqr() - lead * lead * speed > 64.0) return
        lastSound = now
        level.playLocalSound(d.x, d.y, d.z, ModSounds.INTERCEPTOR_FLYBY.get(),
            SoundSource.NEUTRAL, 0.65f, 1f, false)
    }

    fun burst(d: InterceptorDroneEntity, code: Int) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        if (Options.RESULTS.get() && !MiscConfig.HIDE_COMBAT_HUD.get() && d.ownerEntityId == player.id) {
            val label = when (code) {
                101 -> "success"
                102 -> "down"
                103 -> "timeout"
                else -> "burst"
            }
            val color = when (code) {
                101 -> 0x98E6A7
                102 -> 0xFF6868
                else -> 0xFFCA64
            }
            val text = Component.translatable("hud.superbwarfare.interceptor." + label)
            if (code == 103) {
                com.atsuishio.superbwarfare.client.overlay.InterceptorLockOverlay.showSearchEnded(text)
            } else {
                player.displayClientMessage(text.withStyle { it.withColor(color) }, true)
            }
        }
        if (!Options.PARTICLES.get() || d.distanceToSqr(mc.gameRenderer.mainCamera.position) > 1024.0) return
        val chips = ItemParticleOption(ParticleTypes.ITEM, ItemStack(Items.IRON_NUGGET))
        val random = level.random
        repeat(10) { i ->
            val x = random.nextDouble() * 0.72 - 0.36
            val y = random.nextDouble() * 0.40 + 0.03
            val z = random.nextDouble() * 0.72 - 0.36
            val particle: net.minecraft.core.particles.ParticleOptions =
                if (i < 6) chips else ParticleTypes.ELECTRIC_SPARK
            level.addParticle(particle,
                d.x + x, d.y + y, d.z + z, x, y, z)
        }
    }
}
