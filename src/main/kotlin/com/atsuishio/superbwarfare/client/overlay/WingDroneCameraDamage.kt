package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.WingDroneInputLockClient
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.Random

/**
 * Картинка повреждённой камеры. Рисуется ДО приборов: портится только изображение, HUD остаётся читаемым.
 * Повреждена: зерно, мерцание, ползущая тёмная полоса и короткие провалы. Разбита: секунду-полторы нарастающий снег,
 * затем чёрный экран. Сдвига строк здесь нет - это признак повреждённой антенны (WingDroneSignalGlitch).
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneCameraDamage {
    private const val DEATH_TICKS = 30f
    private const val BLACK = 0xFF000000.toInt()

    private var dyingId = -1
    private var dyingSince = 0

    /** F1 был нажат, а мы вернули интерфейс: после выхода из повреждённой камеры скрываем его обратно. */
    private var restoreHideGui = false

    /**
     * F1 скрывает весь интерфейс, а с ним рябь и чёрный экран: оператор снова видел бы картинку. Пока он в мониторе
     * аппарата с повреждённой камерой, интерфейс остаётся включённым. Проверка перед каждым кадром, а не раз в тик,
     * чтобы после нажатия не проскочил чистый кадр.
     */
    @SubscribeEvent
    fun onRenderTick(event: TickEvent.RenderTickEvent) {
        if (event.phase != TickEvent.Phase.START) return
        val mc = Minecraft.getInstance()
        val player = mc.player
        val damaged = player != null && WingDroneInputLockClient.isMonitorActive(player) &&
            WingDroneMonitorItem.findWingDrone(player.level(), player.mainHandItem)?.isCameraDamaged() == true
        if (damaged) {
            if (mc.options.hideGui) {
                mc.options.hideGui = false
                restoreHideGui = true
            }
        } else if (restoreHideGui) {
            mc.options.hideGui = true
            restoreHideGui = false
        }
    }

    /** Картинки нет совсем: всё, что проецируется из мира на экран (рамки, метки, дальномер), рисовать нельзя. */
    fun isBlack(drone: WingDroneEntity): Boolean =
        drone.isCameraDead() && dyingId == drone.id && drone.tickCount - dyingSince >= DEATH_TICKS

    fun draw(g: GuiGraphics, w: Int, h: Int, drone: WingDroneEntity, partialTick: Float) {
        if (!drone.isCameraDead() && dyingId == drone.id) dyingId = -1
        if (!drone.isCameraDamaged() || w <= 0 || h <= 0) return
        var death = 0f
        if (drone.isCameraDead()) {
            // tickCount меньше запомненного: сущность пришла на клиент заново, отсчёт начинается сначала
            if (dyingId != drone.id || drone.tickCount < dyingSince) {
                dyingId = drone.id
                dyingSince = drone.tickCount
            }
            death = ((drone.tickCount - dyingSince + partialTick) / DEATH_TICKS).coerceIn(0f, 1f)
        }
        @Suppress("DEPRECATION")
        g.drawManaged {
            if (isBlack(drone)) g.fill(0, 0, w, h, BLACK)
            else noise(g, w, h, drone.tickCount, partialTick, death)
        }
    }

    private fun noise(g: GuiGraphics, w: Int, h: Int, tick: Int, partialTick: Float, death: Float) {
        // Зерно меняется 20 раз в секунду
        val rnd = Random(tick * 341873128712L)

        // Мерцание яркости и изредка короткий провал почти в черноту
        val dropout = tick % 67 < 3 || tick % 113 < 2
        val dim = if (dropout) 0xD0 else 0x18 + rnd.nextInt(0x28)
        g.fill(0, 0, w, h, (maxOf(dim, (death * 230).toInt()) shl 24))

        // Тёмная полоса ползёт сверху вниз
        val bar = h / 6
        val top = (((tick + partialTick) * 2.5f) % (h + bar)).toInt() - bar
        g.fill(0, top, w, top + bar, 0x70000000)

        // Зерно: светлые и тёмные квадратики; перед смертью камеры их намного больше
        val grains = (450 + 900 * death).toInt()
        for (i in 0 until grains) {
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val size = 1 + rnd.nextInt(2)
            val v = if (rnd.nextBoolean()) 0xD8 else 0x10
            val alpha = 0x50 + rnd.nextInt(0x60)
            g.fill(x, y, x + size, y + size, (alpha shl 24) or (v shl 16) or (v shl 8) or v)
        }
    }
}
