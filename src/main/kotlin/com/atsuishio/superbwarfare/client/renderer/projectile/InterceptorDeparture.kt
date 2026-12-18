package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.world.item.ItemStack
import org.joml.Matrix4f
import org.joml.Vector3f
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.util.RenderUtils

/** Match the last hand-space pivot to the first world-space frame.
 * The held geometry is 1.3 times the size of the flight mesh, before item scale.
 * Only one local shot can be leaving the launcher at any given time.
 */
internal object InterceptorDeparture {
    private var id = -1
    private var sampledAt = -1L
    private var start = -1f
    private val anchor = Vector3f()
    private val correction = Vector3f()
    private val inverse = Matrix4f()

    fun capture(stack: ItemStack, poses: PoseStack, bone: GeoBone) {
        val tag = stack.tag ?: return
        if (!tag.contains(InterceptorItem.TAG_FLIGHT_ID)) return
        val level = mc.level ?: return
        poses.pushPose()
        try {
            RenderUtils.prepMatrixForBone(poses, bone)
            val m = poses.last().pose()
            val f = RenderSystem.getProjectionMatrix().m11()
            val scale = 1.3f * m.getScale(correction).x
            if (scale < 0.05f || f < 0.1f) return
            anchor.set(bone.pivotX / 16f, bone.pivotY / 16f, bone.pivotZ / 16f)
            m.transformPosition(anchor)
            if (anchor.z >= -0.05f) return
            anchor.div(scale)
            anchor.z /= f
            id = tag.getInt(InterceptorItem.TAG_FLIGHT_ID)
            sampledAt = level.gameTime
            start = -1f
        } finally {
            poses.popPose()
        }
    }

    fun align(drone: InterceptorDroneEntity, partial: Float, poses: PoseStack) {
        if (drone.id != id || mc.player?.id != drone.ownerEntityId ||
            !mc.options.cameraType.isFirstPerson || mc.cameraEntity !== mc.player) return
        val age = drone.tickCount.toFloat() + partial
        if (start < 0f) {
            if (drone.level().gameTime - sampledAt !in 0L..2L) return
            val m = poses.last().pose()
            inverse.set(m).invert()
            correction.set(anchor.x, anchor.y, anchor.z * RenderSystem.getProjectionMatrix().m11())
            inverse.transformPosition(correction)
            correction.y -= drone.bbHeight * 0.5f
            if (!correction.lengthSquared().isFinite() || correction.lengthSquared() > 2.25f) {
                id = -1
                return
            }
            start = age
        }
        val t = ((age - start) / 7f).coerceIn(0f, 1f)
        if (t >= 1f) {
            id = -1
            return
        }
        val weight = 1f - t * t * (3f - 2f * t)
        poses.translate(correction.x * weight, correction.y * weight, correction.z * weight)
    }
}
