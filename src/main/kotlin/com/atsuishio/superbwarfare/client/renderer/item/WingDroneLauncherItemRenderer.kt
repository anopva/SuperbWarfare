package com.atsuishio.superbwarfare.client.renderer.item

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.model.entity.WingDroneLauncherModel
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher
import net.minecraft.client.model.geom.EntityModelSet
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import org.joml.Vector3f
import org.joml.Vector4f
import software.bernie.geckolib.cache.`object`.GeoBone
import software.bernie.geckolib.cache.`object`.GeoCube
import software.bernie.geckolib.util.RenderUtils

/**
 * 3D-предмет пусковой: та же geo-модель, что у установленной, в разложенной позе.
 * Поза берётся из initialSnapshot костей, а сами кости не меняются: модель общая с установками в мире.
 * Положение в слоте, руке и на земле задаётся в models/item/wing_drone_launcher_deployer.json.
 */
class WingDroneLauncherItemRenderer(dispatcher: BlockEntityRenderDispatcher, set: EntityModelSet) :
    BlockEntityWithoutLevelRenderer(dispatcher, set) {

    private val model by lazy { WingDroneLauncherModel() }

    override fun renderByItem(
        stack: ItemStack,
        transformType: ItemDisplayContext,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int
    ) {
        val baked = model.getBakedModel(MODEL) ?: return
        val buffer = bufferSource.getBuffer(RenderType.entityCutout(TEXTURE))

        poseStack.pushPose()
        // Центр модели в центр предмета, наибольший размер (длина рельсы) равен одному блоку
        poseStack.translate(0.5, 0.5, 0.5)
        poseStack.scale(SCALE, SCALE, SCALE)
        poseStack.translate(0.0, -CENTER_Y / 16.0, -CENTER_Z / 16.0)
        for (bone in baked.topLevelBones()) renderBone(poseStack, bone, buffer, packedLight, packedOverlay)
        poseStack.popPose()
    }

    private fun renderBone(poseStack: PoseStack, bone: GeoBone, buffer: VertexConsumer, light: Int, overlay: Int) {
        val pose = bone.initialSnapshot
        val x = bone.pivotX / 16.0
        val y = bone.pivotY / 16.0
        val z = bone.pivotZ / 16.0

        poseStack.pushPose()
        poseStack.translate(x, y, z)
        poseStack.mulPose(Axis.ZP.rotation(pose.rotZ))
        poseStack.mulPose(Axis.YP.rotation(pose.rotY))
        poseStack.mulPose(Axis.XP.rotation(pose.rotX))
        poseStack.translate(-x, -y, -z)
        for (cube in bone.cubes) renderCube(poseStack, cube, buffer, light, overlay)
        for (child in bone.childBones) renderBone(poseStack, child, buffer, light, overlay)
        poseStack.popPose()
    }

    private fun renderCube(poseStack: PoseStack, cube: GeoCube, buffer: VertexConsumer, light: Int, overlay: Int) {
        poseStack.pushPose()
        RenderUtils.translateToPivotPoint(poseStack, cube)
        RenderUtils.rotateMatrixAroundCube(poseStack, cube)
        RenderUtils.translateAwayFromPivotPoint(poseStack, cube)
        val matrix = poseStack.last().pose()
        val normalMatrix = poseStack.last().normal()
        for (quad in cube.quads()) {
            if (quad == null) continue
            val normal = normalMatrix.transform(Vector3f(quad.normal()))
            RenderUtils.fixInvertedFlatCube(cube, normal)
            for (vertex in quad.vertices()) {
                val p = vertex.position()
                val v = matrix.transform(Vector4f(p.x(), p.y(), p.z(), 1f))
                buffer.vertex(
                    v.x(), v.y(), v.z(), 1f, 1f, 1f, 1f, vertex.texU(), vertex.texV(),
                    overlay, light, normal.x(), normal.y(), normal.z()
                )
            }
        }
        poseStack.popPose()
    }

    companion object {
        private val MODEL = loc("geo/wing_drone_launcher.geo.json")
        private val TEXTURE = loc("textures/entity/wing_drone_launcher.png")

        // Габариты модели в пикселях: длина 41,7, центр y = 8,3, z = -13,9. При смене модели обновить
        private const val CENTER_Y = 8.3
        private const val CENTER_Z = -13.9
        private const val SCALE = 16f / 41.7f
    }
}
