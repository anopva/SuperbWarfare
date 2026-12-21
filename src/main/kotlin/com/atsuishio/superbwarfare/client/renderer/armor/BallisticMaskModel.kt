package com.atsuishio.superbwarfare.client.renderer.armor

import com.atsuishio.superbwarfare.Mod
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import net.minecraft.client.model.HumanoidModel
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraft.world.entity.LivingEntity
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/** Head-local mesh. Forge supplies the armor texture, lighting and glint buffer. */
class BallisticMaskModel : HumanoidModel<LivingEntity>(
    Minecraft.getInstance().entityModels.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)
) {
    override fun renderToBuffer(
        stack: PoseStack, buffer: VertexConsumer, light: Int, overlay: Int,
        red: Float, green: Float, blue: Float, alpha: Float
    ) {
        if (!head.visible) return
        stack.pushPose()
        try {
            if (young) {
                stack.scale(0.75f, 0.75f, 0.75f)
                stack.translate(0f, 1f, 0f)
            }
            head.translateAndRotate(stack)
            val pose = stack.last()
            for (v in vertices) {
                buffer.vertex(pose.pose(), v.x, v.y, v.z)
                    .color(red, green, blue, alpha)
                    .uv(v.u, v.v).overlayCoords(overlay).uv2(light)
                    .normal(pose.normal(), v.nx, v.ny, v.nz).endVertex()
            }
        } finally {
            stack.popPose()
        }
    }

    private class Vertex(
        val x: Float, val y: Float, val z: Float, val u: Float, val v: Float,
        val nx: Float, val ny: Float, val nz: Float
    )

    companion object : ResourceManagerReloadListener {
        private val modelId = Mod.loc("models/mesh/ballistic_mask.geo.json")
        private var vertices = emptyArray<Vertex>()

        override fun onResourceManagerReload(manager: ResourceManager) {
            val root = manager.getResourceOrThrow(modelId).openAsReader().use {
                JsonParser.parseReader(it).asJsonObject
            }
            val geometry = root.getAsJsonArray("minecraft:geometry")[0].asJsonObject
            val result = ArrayList<Vertex>()
            for (bone in geometry.getAsJsonArray("bones")) {
                val mesh = bone.asJsonObject.getAsJsonObject("poly_mesh") ?: continue
                require(mesh.get("normalized_uvs").asBoolean)
                val positions = mesh.getAsJsonArray("positions")
                val normals = mesh.getAsJsonArray("normals")
                val uvs = mesh.getAsJsonArray("uvs")
                for (face in mesh.getAsJsonArray("polys")) {
                    val indices = face.asJsonArray
                    require(indices.size() in 3..4)
                    // The armor buffer uses quads. Repeat the first corner for triangles.
                    for (i in 0..3) {
                        val index = indices[i % indices.size()].asJsonArray
                        val p = positions[index[0].asInt].asJsonArray
                        val n = normals[index[1].asInt].asJsonArray
                        val uv = uvs[index[2].asInt].asJsonArray
                        // Mesh exporter mirrors position X, but stores Blockbench normals.
                        result.add(Vertex(
                            p.f(0) / 16f, -p.f(1) / 16f, p.f(2) / 16f,
                            uv.f(0), 1f - uv.f(1), -n.f(0), -n.f(1), n.f(2)
                        ))
                    }
                }
            }
            require(result.isNotEmpty()) { "No polygon faces in $modelId" }
            vertices = result.toTypedArray()
        }

        private fun JsonArray.f(index: Int) = get(index).asFloat
    }
}

@EventBusSubscriber(modid = "superbwarfare", bus = EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object BallisticMaskClient {
    @SubscribeEvent
    fun registerMaskReload(event: RegisterClientReloadListenersEvent) {
        event.registerReloadListener(BallisticMaskModel)
    }
}
