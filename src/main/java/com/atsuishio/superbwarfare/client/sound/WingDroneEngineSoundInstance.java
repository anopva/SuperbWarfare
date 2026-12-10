package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/**
 * Циклический звук работающего двигателя «Wing Drone» на пусковой.
 * Два экземпляра на одну установку: ближний (wing_drone_engine_loop) и дальний (wing_drone_engine_loop_far),
 * громкость которых зависит от расстояния до игрока. Звук плавно нарастает вместе с раскруткой винта
 * и сам останавливается, когда двигатель выключен или установка удалена.
 */
public class WingDroneEngineSoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneLauncherEntity launcher;
    private final boolean far;

    public WingDroneEngineSoundInstance(WingDroneLauncherEntity launcher, SoundEvent sound, boolean far) {
        super(sound, SoundSource.NEUTRAL, launcher.level().getRandom());
        this.launcher = launcher;
        this.far = far;
        this.looping = true;
        this.delay = 0;
        this.volume = 0.01f;
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
    }

    @Override
    public void tick() {
        var player = Minecraft.getInstance().player;
        if (launcher.isRemoved() || player == null || !launcher.isEngineRunning()) {
            this.stop();
            return;
        }
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();

        // Нарастание вместе со звуком запуска: громкий цикл начинается к концу раскрутки
        float spin = Mth.clamp((launcher.getEngineTicks() - WingDroneLauncherEntity.ENGINE_LOOP_FADE_START) / 20f, 0f, 1f);
        double dist = player.distanceTo(launcher);
        float distFactor;
        if (far) {
            distFactor = (float) Mth.clamp((dist - 40.0) / 60.0, 0.0, 1.0);
        } else {
            distFactor = (float) Mth.clamp(1.0 - (dist - 60.0) / 100.0, 0.0, 1.0);
        }
        this.volume = Math.max(0.0001f, spin * distFactor);
        // Лёгкий подъём тона по мере выхода на обороты
        this.pitch = 0.9f + 0.1f * spin;
    }
}
