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
    /** Сглаженный тон и затухание при остановке двигателя (без резкого обрыва цикла). */
    private float smoothPitch = -1.0f;
    private int fadeOut = -1;
    private static final int FADE_OUT_TICKS = 8;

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
        if (launcher.isRemoved() || player == null) {
            this.stop();
            return;
        }
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
        if (fadeOut < 0 && !launcher.isEngineIgnited()) fadeOut = 0;
        if (fadeOut >= 0) {
            // Двигатель остановлен: громкость быстро затихает, тон идёт вниз (параллельно играет звук остановки)
            fadeOut++;
            if (fadeOut >= FADE_OUT_TICKS) {
                this.stop();
                return;
            }
            this.volume *= 0.65f;
            this.pitch = Math.max(0.4f, this.pitch - 0.02f);
            return;
        }

        // Громкость и тон нарастают вместе с оборотами винта (та же кривая smootherstep, что у угла винта):
        // двигатель заводится с низкого тона и тихо, без резкого включения «свирепого» звука.
        float rpm = launcher.getEngineSpin(0f);
        // Кроссфейд со звуком запуска (он затихает с 26-го по 62-й тик): цикл входит по sin, запуск уходит по cos,
        // суммарная громкость остаётся ровной и на стыке нет скачка.
        float t = launcher.getEngineTicks();
        float s = Mth.clamp((t - 14f) / 48f, 0f, 1f);
        s = s * s * (3f - 2f * s);
        float rise = Mth.sin(s * ((float) Math.PI / 2f));
        double dist = player.distanceTo(launcher);
        float distFactor;
        if (far) {
            distFactor = (float) Mth.clamp((dist - 40.0) / 60.0, 0.0, 1.0);
        } else {
            distFactor = (float) Mth.clamp(1.0 - (dist - 60.0) / 100.0, 0.0, 1.0);
        }
        // Плавное приближение к целевому значению (раз в тик), чтобы не было ступенек
        // Мощность на рельсе: чем она ниже, тем звук тише и ниже (при падении мощности без оператора звук плавно уходит)
        float powerFactor = WingDroneLauncherEntity.propellerSpeedFactor(launcher.getRailPower());
        float targetVolume = Math.max(0.0001f, rise * distFactor * (0.4f + 0.6f * powerFactor));
        this.volume += (targetVolume - this.volume) * 0.35f;
        float targetPitch = (0.55f + 0.45f * rpm) * (0.75f + 0.25f * powerFactor);
        smoothPitch = smoothPitch < 0.0f ? targetPitch : smoothPitch + (targetPitch - smoothPitch) * 0.2f;
        this.pitch = smoothPitch;
    }
}
