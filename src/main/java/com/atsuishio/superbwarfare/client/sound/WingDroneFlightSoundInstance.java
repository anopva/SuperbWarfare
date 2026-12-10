package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/** Client-side spatial loop attached to the moving Wing Drone entity. */
public final class WingDroneFlightSoundInstance extends AbstractTickableSoundInstance {
    private final WingDroneEntity wingDrone;
    private final boolean distant;
    /** 1 = двигатель работает, 0 = заглох. Падает за секунду после потери связи. */
    private float engineFade = 1.0F;
    /** Плавное включение звука при появлении аппарата (около полсекунды), без щелчка при смене с пусковой. */
    private float intro = 0.0F;

    public WingDroneFlightSoundInstance(WingDroneEntity wingDrone, SoundEvent event, boolean distant) {
        super(event, SoundSource.NEUTRAL, wingDrone.level().getRandom());
        this.wingDrone = wingDrone;
        this.distant = distant;
        this.looping = true;
        this.delay = 0;
        this.volume = 0.0F;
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

        // Расстояние от камеры, а не от игрока: оператор с монитором смотрит из самого аппарата
        // и должен слышать двигатель, даже когда стоит далеко от него.
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double distance = camera.distanceTo(wingDrone.position());
        float near = 1.0F - Mth.clamp((float) ((distance - 24.0) / 120.0), 0.0F, 1.0F);
        float farIn = Mth.clamp((float) ((distance - 28.0) / 42.0), 0.0F, 1.0F);
        float farOut = 1.0F - Mth.clamp((float) ((distance - 190.0) / 90.0), 0.0F, 1.0F);
        float altitudeFactor = Mth.clamp(1.0F - (float) Math.max(0.0, wingDrone.getY() - camera.y) / 900.0F, 0.55F, 1.0F);
        // Без связи двигатель глохнет: звук затихает и падает по тону
        if (wingDrone.isCrashing()) {
            engineFade = Math.max(0.0F, engineFade - 0.05F);
        } else if (wingDrone.getEngineState() != WingDroneEntity.ENGINE_RUNNING) {
            // Случайная остановка двигателя: цикл быстро затихает и снова нарастает, когда двигатель схватил
            engineFade = Math.max(0.0F, engineFade - 0.12F);
        } else {
            engineFade = Math.min(1.0F, engineFade + 0.15F);
        }
        intro = Math.min(1.0F, intro + 0.1F);
        this.volume = (distant ? farIn * farOut : near) * altitudeFactor * engineFade * intro;
        float basePitch = Mth.clamp(0.82F + (float) wingDrone.getDeltaMovement().length() * 0.28F, 0.8F, 1.15F);
        this.pitch = Mth.clamp(basePitch - (1.0F - engineFade) * 0.3F, 0.5F, 2.0F);
    }
}
