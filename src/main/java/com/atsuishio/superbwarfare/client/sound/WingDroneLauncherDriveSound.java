package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Циклический звук привода пусковой «Wing Drone» (поворот платформы или подъём направляющей).
 * Один экземпляр на ось: создаётся, когда привод начинает движение, и сам останавливается,
 * когда привод встал или сущность удалена.
 */
public class WingDroneLauncherDriveSound extends AbstractTickableSoundInstance {
    private final WingDroneLauncherEntity launcher;
    private final boolean yawAxis;

    public WingDroneLauncherDriveSound(WingDroneLauncherEntity launcher, SoundEvent sound, boolean yawAxis) {
        super(sound, SoundSource.NEUTRAL, launcher.level().getRandom());
        this.launcher = launcher;
        this.yawAxis = yawAxis;
        this.looping = true;
        this.delay = 0;
        this.volume = 0.8f;
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
    }

    @Override
    public void tick() {
        boolean moving = yawAxis ? launcher.isMovingYaw() : launcher.isMovingPitch();
        if (launcher.isRemoved() || !moving) {
            this.stop();
            return;
        }
        this.x = launcher.getX();
        this.y = launcher.getY();
        this.z = launcher.getZ();
    }
}
