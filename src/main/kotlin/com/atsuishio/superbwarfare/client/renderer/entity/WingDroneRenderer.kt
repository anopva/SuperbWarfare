package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.WingDroneModel
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider
import software.bernie.geckolib.renderer.GeoEntityRenderer

class WingDroneRenderer(context: EntityRendererProvider.Context) :
    GeoEntityRenderer<WingDroneEntity>(context, WingDroneModel()) {
    init {
        shadowRadius = 0.55f
    }
}
