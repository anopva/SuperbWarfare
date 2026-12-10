package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Звук запуска двигателя «Wing Drone» (wing_drone_engine_start, 3 секунды раскрутки).
 * Играется на клиенте и привязан к пусковой: идёт вместе с раскруткой винта, замолкает, если двигатель выключили
 * или установку убрали. Громкость и дальность слышимости задаёт sounds.json (attenuation_distance).
 */
public class WingDroneEngineStartSoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneLauncherEntity launcher;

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
        if (launcher.isRemoved() || !launcher.isEngineRunning()) {
            this.stop();
            return;
        }
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
    }
}
