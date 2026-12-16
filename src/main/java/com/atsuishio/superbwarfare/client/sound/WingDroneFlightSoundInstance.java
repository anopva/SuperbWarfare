package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.client.WingDroneEngineSoundClient;
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/**
 * Дальний цикл двигателя Wing Drone (клиент). Ближний цикл играет база через {@link WingDroneEntity#getEngineSoundVolume()},
 * громкость дальнего и затухание двигателя берутся из {@link WingDroneEngineSoundClient} и {@link WingDroneEntity#getEngineFade()}.
 */
public final class WingDroneFlightSoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneEntity wingDrone;
    /** Плавное включение звука при появлении аппарата (около полсекунды), без щелчка при смене с пусковой. */
    private float intro = 0.0F;
    /** Сглаженные громкость и тон: скорость и расстояние меняются от тика к тику рывками, на слух это дёрганье. */
    private float smoothVolume = 0.0F;
    private float smoothPitch = -1.0F;

    public WingDroneFlightSoundInstance(WingDroneEntity wingDrone, SoundEvent event) {
        super(event, SoundSource.NEUTRAL, wingDrone.level().getRandom());
        this.wingDrone = wingDrone;
        this.looping = true;
        this.delay = 0;
        // Не 0: SoundEngine.play пропускает звук с нулевой громкостью на старте (canStartSilent = false), и цикл не играл бы никогда
        this.volume = 0.01F;
        this.x = wingDrone.getX();
        this.y = wingDrone.getY();
        this.z = wingDrone.getZ();
    }

    @Override
    public void tick() {
        var player = Minecraft.getInstance().player;
        if (player == null || wingDrone.isRemoved()) {
            stop();
            return;
        }

        this.x = wingDrone.getX();
        this.y = wingDrone.getY();
        this.z = wingDrone.getZ();

        float engineFade = wingDrone.getEngineFade();
        intro = Math.min(1.0F, intro + 0.1F);
        smoothVolume += (WingDroneEngineSoundClient.farVolume(wingDrone) * intro - smoothVolume) * 0.3F;
        this.volume = smoothVolume;
        // Тон берём у ближнего цикла (там же доплер), а не считаем свой: у обоих циклов основная частота одна (около 104 Гц), и при разном
        // тоне (ближний 0,6-1,5 с доплером до 10%, дальний 0,8-1,15) они давали биения около 10 и 20 Гц, на слух сильное дёрганье.
        // Своя формула остаётся запасной, пока ближнего цикла нет.
        if (wingDrone.nearEngineSound instanceof WingDroneSmoothEngineSoundInstance near && !near.isStopped()) {
            smoothPitch = near.getPitch();
        } else {
            float basePitch = Mth.clamp(0.82F + (float) wingDrone.getDeltaMovement().length() * 0.28F, 0.8F, 1.15F);
            float targetPitch = Mth.clamp(basePitch - (1.0F - engineFade) * 0.3F, 0.5F, 2.0F);
            smoothPitch = smoothPitch < 0.0F ? targetPitch : smoothPitch + (targetPitch - smoothPitch) * 0.12F;
        }
        this.pitch = smoothPitch;
    }
}
