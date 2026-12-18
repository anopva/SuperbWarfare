package com.atsuishio.superbwarfare.client.renderer.item

import software.bernie.geckolib.cache.`object`.GeoBone

// Only these animated bones have identity transforms in the bind pose.
// Keep authored wing rotations, pivots, and item display transforms intact.
internal inline fun withInterceptorIconPose(bone: GeoBone, draw: () -> Unit) {
    val n = bone.name
    if (n != "root" && n != "bone" && n != "launcher" && n != "drone" &&
        n != "trigger" && !n.startsWith("clamp_") && !n.endsWith("_prop")) {
        draw()
        return
    }
    val x = bone.posX
    val y = bone.posY
    val z = bone.posZ
    val rx = bone.rotX
    val ry = bone.rotY
    val rz = bone.rotZ
    val sx = bone.scaleX
    val sy = bone.scaleY
    val sz = bone.scaleZ
    try {
        bone.posX = 0f
        bone.posY = 0f
        bone.posZ = 0f
        bone.rotX = 0f
        bone.rotY = 0f
        bone.rotZ = 0f
        bone.scaleX = 1f
        bone.scaleY = 1f
        bone.scaleZ = 1f
        draw()
    } finally {
        bone.posX = x
        bone.posY = y
        bone.posZ = z
        bone.rotX = rx
        bone.rotY = ry
        bone.rotZ = rz
        bone.scaleX = sx
        bone.scaleY = sy
        bone.scaleZ = sz
    }
}
