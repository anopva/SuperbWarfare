package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/**
 * Звук запуска двигателя «Wing Drone» (wing_drone_engine_start, 3 секунды раскрутки).
 * Играется на клиенте и привязан к пусковой: идёт вместе с раскруткой винта, замолкает, если двигатель выключили
 * или установку убрали. Громкость и дальность слышимости задаёт sounds.json (attenuation_distance).
 */
public class WingDroneEngineStartSoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneLauncherEntity launcher;
    /** Сколько тиков звук затихает после остановки двигателя (прерванный запуск без топлива), а не обрывается. */
    private int fadeOut = -1;
    private float lastVolume = 1.6f;
    private static final int FADE_OUT_TICKS = 6;

    public WingDroneEngineStartSoundInstance(WingDroneLauncherEntity launcher, SoundEvent sound) {
        super(sound, SoundSource.NEUTRAL, launcher.level().getRandom());
        this.launcher = launcher;
        this.looping = false;
        this.delay = 0;
        this.volume = 1.6f;
        this.pitch = 1.0f;
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
    }

    @Override
    public void tick() {
        if (launcher.isRemoved()) {
            this.stop();
            return;
        }
        if (!launcher.isEngineRunning()) {
            // Запуск прервался: звук быстро затихает и чуть падает по тону, без резкого обрыва
            fadeOut++;
            if (fadeOut < 0) fadeOut = 0;
            float k = 1.0f - fadeOut / (float) FADE_OUT_TICKS;
            if (k <= 0.0f) {
                this.stop();
                return;
            }
            this.volume = lastVolume * k;
            this.pitch = 1.0f - 0.12f * (1.0f - k);
            return;
        }
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
        // Звук запуска плавно уходит под цикл двигателя (кроссфейд с WingDroneEngineSoundInstance), а не обрывается
        float t = launcher.getEngineTicks();
        if (t >= 64f) {
            this.stop();
            return;
        }
        float s = Mth.clamp((t - 26f) / 36f, 0f, 1f);
        s = s * s * (3f - 2f * s);
        this.volume = 1.6f * Mth.cos(s * ((float) Math.PI / 2f));
        this.lastVolume = this.volume;
    }
}
