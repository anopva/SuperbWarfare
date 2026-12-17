package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Звук пролёта Wing Drone мимо игрока (клиент). Двигается вместе с аппаратом (пик файла приходится на момент пролёта,
 * см. WingDroneFlybyClient). Как только аппарат удалён (взрыв, сбит, вышел из зоны трекинга), звук затихает, а не
 * доигрывает оставшиеся секунды файла.
 */
public final class WingDroneFlybySoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneEntity wingDrone;
    private final float baseVolume;
    /** После удаления аппарата звук затихает за несколько тиков, а не обрывается. */
    private int fadeOut = 0;
    private static final int FADE_OUT_TICKS = 6;

    public WingDroneFlybySoundInstance(WingDroneEntity wingDrone, SoundEvent event, float volume, float pitch) {
        super(event, SoundSource.NEUTRAL, wingDrone.level().getRandom());
        this.wingDrone = wingDrone;
        this.looping = false;
        this.delay = 0;
        this.volume = volume;
        this.baseVolume = volume;
        this.pitch = pitch;
        this.x = wingDrone.getX();
        this.y = wingDrone.getY();
        this.z = wingDrone.getZ();
    }

    @Override
    public void tick() {
        if (!wingDrone.isRemoved()) {
            this.x = wingDrone.getX();
            this.y = wingDrone.getY();
            this.z = wingDrone.getZ();
        } else {
            fadeOut++;
            float k = 1.0F - fadeOut / (float) FADE_OUT_TICKS;
            if (k <= 0.0F) {
                stop();
            } else {
                this.volume = baseVolume * k;
            }
        }
    }
}
