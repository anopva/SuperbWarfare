package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.entity.projectile.InterceptorDroneEntity
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.worldToScreen
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorLockOverlay : CommonOverlay("interceptor_lock") {
    private const val AMBER = 0xFFFFC45B.toInt()
    private const val RED = 0xFFFF6060.toInt()
    private const val GREY = 0xFFA6AFB1.toInt()
    private const val GREEN = 0xFF9ADB99.toInt()
    private const val PREFIX = "hud.superbwarfare.interceptor."
    private const val ROWS = 3

    private class Track(val drone: InterceptorDroneEntity, val since: Long, val number: Int) {
        var target = -1
        var lockedAt = 0L
    }

    private class Notice(val text: Component, val kind: Int, val color: Int, val until: Long)
    private val notices = ArrayList<Notice>(ROWS)
    private var noticeLevel: net.minecraft.client.multiplayer.ClientLevel? = null

    fun showNotice(text: Component, kind: Int) {
        val level = com.atsuishio.superbwarfare.tools.mc.level ?: return
        if (MiscConfig.HIDE_COMBAT_HUD.get()) return
        if (noticeLevel !== level) notices.clear()
        noticeLevel = level
        // Mode changes and identical alerts refresh in place.
        for (i in notices.lastIndex downTo 0) {
            if (notices[i].kind == kind && (kind < 100 || notices[i].text == text)) notices.removeAt(i)
        }
        val color = when (kind) {
            101 -> GREEN
            102, 1, 3, 5, 6 -> RED
            4 -> GREY
            else -> AMBER
        }
        if (notices.size >= ROWS) notices.removeAt(0)
        notices.add(Notice(text, kind, color, level.gameTime + 60L))
    }

    private var sequence = 0
    private val tracks = ArrayList<Track>(ROWS)
    private val marked = IntArray(ROWS)

    // Called on the client simulation thread after owner data arrives.
    fun observe(drone: InterceptorDroneEntity) {
        if (drone.isRemoved || drone.ownerEntityId < 0 ||
            drone.ownerEntityId != com.atsuishio.superbwarfare.tools.localPlayer?.id) return
        val now = drone.level().gameTime
        val track = tracks.firstOrNull { it.drone === drone }
            ?: Track(drone, now, ++sequence).also { tracks.add(it) }
        if (track.target != drone.lockTargetId) {
            track.target = drone.lockTargetId
            track.lockedAt = now
        }
    }

    @SubscribeEvent
    fun cleanup(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END || (tracks.isEmpty() && notices.isEmpty())) return
        val level = com.atsuishio.superbwarfare.tools.mc.level
        val owner = com.atsuishio.superbwarfare.tools.localPlayer?.id
        if (level == null || owner == null || level !== noticeLevel) notices.clear()
        else for (i in notices.lastIndex downTo 0) {
            if (level.gameTime >= notices[i].until) notices.removeAt(i)
        }
        if (notices.isEmpty()) noticeLevel = null
        for (i in tracks.lastIndex downTo 0) {
            val d = tracks[i].drone
            if (d.isRemoved || d.level() !== level || d.ownerEntityId != owner) tracks.removeAt(i)
        }
        if (tracks.isEmpty()) sequence = 0
    }

    override fun shouldRender() = !MiscConfig.HIDE_COMBAT_HUD.get() && super.shouldRender()

    override fun RenderContext.render() {
        val held = player.mainHandItem
        val launcher = held.item is InterceptorItem
        if (!launcher && tracks.isEmpty() && notices.isEmpty()) return
        val level = player.level()
        val now = level.gameTime
        val g = guiGraphics
        val font = mc.font
        var y = 8
        fun row(text: Component, color: Int, progress: Float = -1f) {
            val width = maxOf(112, font.width(text) + 13)
            g.fill(8, y, 8 + width, y + 15, 0xA5101516.toInt())
            g.fill(8, y, 10, y + 15, color)
            g.drawString(font, text, 15, y + 3, color, false)
            if (progress >= 0f) {
                val end = 10 + ((width - 2) * progress.coerceIn(0f, 1f)).toInt()
                if (end > 10) g.fill(10, y + 13, end, y + 15, color)
            }
            y += 17
        }

        if (!launcher && tracks.size == 1) {
            val mode = tracks[0].drone.hudTargetMode
            row(Component.translatable(PREFIX + "mode", Component.translatable(
                InterceptorDroneEntity.targetModeKey(mode))), AMBER)
        }
        if (launcher) {
            val mode = (held.tag?.getInt(InterceptorItem.TAG_TARGET_MODE) ?: 0)
                .coerceIn(0, InterceptorDroneEntity.TARGET_MODE_LAST)
            row(Component.translatable(PREFIX + "mode", Component.translatable(
                InterceptorDroneEntity.targetModeKey(mode))), AMBER)
            val spin = InterceptorItem.isSpinningUp(held)
            if (spin || InterceptorItem.isReloading(held)) {
                val key = if (spin) InterceptorItem.TAG_SPINUP_START else InterceptorItem.TAG_RELOAD_START
                val length = if (spin) InterceptorItem.SPINUP_TICKS else InterceptorItem.RELOAD_TICKS
                val elapsed = (now - (held.tag?.getLong(key) ?: now)).toFloat() + partialTick
                val fraction = (elapsed / length.toFloat()).coerceIn(0f, 1f)
                val label = if (spin) "spin_progress" else "reload_progress"
                row(Component.translatable(PREFIX + label, (fraction * 100).toInt()),
                    if (fraction >= 0.95f) GREEN else AMBER, fraction)
            }
        }

        var rows = 0
        var extra = 0
        var marks = 0
        for (track in tracks) {
            val d = track.drone
            if (d.isRemoved || d.level() !== level || d.ownerEntityId != player.id) continue
            if (d.isOutOfFuel && now - track.since > 1800L) continue
            if (rows >= ROWS) {
                extra++
                continue
            }
            rows++
            val line = Component.literal("INT-${track.number}  ")
            if (d.isClimbing && !d.isOutOfFuel) {
                row(line.append(Component.translatable(PREFIX + "climbing")), AMBER)
                continue
            }
            if (d.isOutOfFuel) {
                row(line.append(Component.translatable(PREFIX + "status.lost")), GREY)
                continue
            }
            if (d.lockTargetId < 0) {
                row(line.append(Component.translatable(PREFIX + "status.searching"))
                    .append(".".repeat(1 + ((now / 6) % 3).toInt())), AMBER)
                continue
            }
            line.append(Component.translatable(PREFIX + "status.locked"))
            val target = level.getEntity(d.lockTargetId)
            if (target == null) {
                row(line, RED)
                continue
            }
            val pos = target.getPosition(partialTick).add(0.0, target.bbHeight / 2.0, 0.0)
            val distance = pos.distanceTo(d.getPosition(partialTick)).toInt()
            val duration = ((now - track.lockedAt).toFloat() + partialTick).coerceIn(0f, 5f)
            val remaining = 1f - duration / 5f
            val color = if (duration < 2f) AMBER else RED
            row(line.append("  ").append(Component.translatable(PREFIX + "distance", distance)), color)
            var duplicate = false
            for (i in 0 until marks) if (marked[i] == target.id) duplicate = true
            if (duplicate) continue
            marked[marks++] = target.id
            val p = pos.worldToScreen()
            if (p.z <= 0.0 || p.x < 0.0 || p.x > screenWidth || p.y < 0.0 || p.y > screenHeight) continue
            val half = Mth.clamp(160.0 / (pos.distanceTo(cameraPos) + 4.0), 8.0, 26.0).toInt()
            drawBrackets(g, p.x.toInt(), p.y.toInt(), half + (10 * remaining * remaining).toInt(), color)
        }
        if (extra > 0) row(Component.literal("+$extra"), GREY)
        if (level === noticeLevel) {
            for (i in notices.indices) {
                val n = notices[i]
                if (now < n.until) row(n.text, n.color)
            }
        }
    }

    /** Четыре уголка вокруг точки (x, y); [half] — половина стороны рамки, длина уголка — треть стороны */
    private fun drawBrackets(g: GuiGraphics, x: Int, y: Int, half: Int, color: Int) {
        val len = Mth.clamp(half / 2, 3, 10)
        val l = x - half
        val r = x + half
        val t = y - half
        val b = y + half
        // верх-лево
        g.fill(l, t, l + len, t + 1, color); g.fill(l, t, l + 1, t + len, color)
        // верх-право
        g.fill(r - len, t, r, t + 1, color); g.fill(r - 1, t, r, t + len, color)
        // низ-лево
        g.fill(l, b - 1, l + len, b, color); g.fill(l, b - len, l + 1, b, color)
        // низ-право
        g.fill(r - len, b - 1, r, b, color); g.fill(r - 1, b - len, r, b, color)
    }
}
