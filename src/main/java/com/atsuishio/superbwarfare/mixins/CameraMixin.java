package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.client.WingDroneCameraClient;
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.atsuishio.superbwarfare.init.ModItems;
import com.atsuishio.superbwarfare.item.gun.GunItem;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.joml.Math;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow(aliases = "Lnet/minecraft/client/Camera;setRotation(FF)V")
    protected abstract void setRotation(float p_90573_, float p_90574_);

    @Shadow(aliases = "Lnet/minecraft/client/Camera;setPosition(DDD)V")
    protected abstract void setPosition(double p_90585_, double p_90586_, double p_90587_);

    @Inject(at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setRotation(FF)V", ordinal = 0),
            method = "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            cancellable = true)
    private void onSetup(BlockGetter level, Entity entity, boolean detached, boolean mirrored, float partialTicks, CallbackInfo info) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;

        if (player != null) {
            ItemStack stack = player.getMainHandItem();

            if (stack.getItem() == ModItems.WING_DRONE_MONITOR.get()
                    && stack.getOrCreateTag().getBoolean(WingDroneMonitorItem.USING)
                    && stack.getOrCreateTag().getBoolean(WingDroneMonitorItem.LINKED)) {
                String wingDroneId = stack.getOrCreateTag().getString(WingDroneMonitorItem.LINKED_WING_DRONE);
                Entity found = EntityFindUtil.findEntity(player.level(), wingDroneId);
                if (found instanceof WingDroneEntity wingDrone) {
                    // Интерполяция по partialTicks: сущность двигается раз в тик, без неё камера дёргается.
                    double x = wingDrone.getX();
                    double y = wingDrone.getY();
                    double z = wingDrone.getZ();
                    double dx = x - wingDrone.xo;
                    double dy = y - wingDrone.yo;
                    double dz = z - wingDrone.zo;
                    // Телепорт или первый кадр после появления: старая позиция недостоверна, не интерполируем.
                    if (dx * dx + dy * dy + dz * dz < 64.0) {
                        x = Mth.lerp((double) partialTicks, wingDrone.xo, x);
                        y = Mth.lerp((double) partialTicks, wingDrone.yo, y);
                        z = Mth.lerp((double) partialTicks, wingDrone.zo, z);
                    }
                    // Дополнительно сглаживаем только позицию операторской камеры: физика и хитбокс не меняются.
                    Vec3 smoothed = WingDroneCameraClient.smoothCameraPosition(wingDrone, new Vec3(x, y, z));
                    x = smoothed.x;
                    y = smoothed.y;
                    z = smoothed.z;
                    // Мышь двигает камеру относительно корпуса, а не игрока
                    WingDroneCameraClient.applyMouse(player);
                    float[] view = WingDroneCameraClient.composeView(
                            Mth.rotLerp(partialTicks, wingDrone.yRotO, wingDrone.getYRot()),
                            Mth.lerp(partialTicks, wingDrone.xRotO, wingDrone.getXRot()));
                    float yaw = view[0];
                    float pitch = view[1];

                    CameraType cameraType = mc.options.getCameraType();
                    Vec3 forward = Vec3.directionFromRotation(pitch, yaw);
                    if (cameraType == CameraType.FIRST_PERSON) {
                        // Бортовая камера стоит в объективе подвеса под носом модели и поворачивается вместе с ним.
                        // Прежняя точка FPV (0, 0.075, 0.18) для этой модели оказывалась примерно на 0.7 блока
                        // ниже фюзеляжа и на 0.7 блока позади объектива, поэтому картинка шла не с камеры на модели.
                        Vec3 eye = WingDroneCameraClient.onboardCameraPosition(x, y, z,
                                Mth.rotLerp(partialTicks, wingDrone.yRotO, wingDrone.getYRot()),
                                Mth.lerp(partialTicks, wingDrone.xRotO, wingDrone.getXRot()),
                                wingDrone.getBank(partialTicks), yaw, pitch);
                        setRotation(yaw, pitch);
                        setPosition(eye.x, eye.y, eye.z);
                    } else if (cameraType == CameraType.THIRD_PERSON_FRONT) {
                        // Передний внешний ракурс: камера перед носом и смотрит назад на модель.
                        setRotation(yaw + 180.0F, -pitch);
                        setPosition(x + forward.x * 4.0, y + 1.1 + forward.y * 4.0, z + forward.z * 4.0);
                    } else {
                        // Задний внешний ракурс: камера следует позади самолёта; сама модель остаётся видимой.
                        setRotation(yaw, pitch);
                        setPosition(x - forward.x * 4.0, y + 1.1 - forward.y * 4.0, z - forward.z * 4.0);
                    }
                    info.cancel();
                } else if (EntityFindUtil.findEntity(player.level(),
                        stack.getOrCreateTag().getString(WingDroneMonitorItem.LINKED_LAUNCHER)) instanceof WingDroneLauncherEntity launcher
                        && launcher.hasDrone()) {
                    // Аппарат ещё на направляющей: камера смотрит вдоль рельсы из точки, где он стоит
                    float aimYaw = launcher.getAimYaw(partialTicks);
                    float elevation = launcher.getElevation(partialTicks);
                    Vec3 start = launcher.railStartPosition(aimYaw, elevation);
                    // Мышь двигает камеру относительно рельсы так же, как у летящего аппарата
                    WingDroneCameraClient.applyMouse(player);
                    float[] railView = WingDroneCameraClient.composeView(aimYaw, -elevation);
                    Vec3 railForward = Vec3.directionFromRotation(-elevation, aimYaw);
                    Vec3 railUp = Vec3.directionFromRotation(-elevation - 90f, aimYaw);
                    CameraType cameraType = mc.options.getCameraType();
                    if (cameraType == CameraType.FIRST_PERSON) {
                        // Бортовая точка на оси направляющей — без глобального смещения по X/Z.
                        setRotation(railView[0], railView[1]);
                        setPosition(start.x + railForward.x * 0.9 + railUp.x * 0.35,
                                start.y + railForward.y * 0.9 + railUp.y * 0.35,
                                start.z + railForward.z * 0.9 + railUp.z * 0.35);
                    } else if (cameraType == CameraType.THIRD_PERSON_FRONT) {
                        setRotation(railView[0] + 180.0F, -railView[1]);
                        setPosition(start.x + railForward.x * 4.0 + railUp.x * 1.1,
                                start.y + railForward.y * 4.0 + railUp.y * 1.1,
                                start.z + railForward.z * 4.0 + railUp.z * 1.1);
                    } else {
                        setRotation(railView[0], railView[1]);
                        setPosition(start.x - railForward.x * 4.0 + railUp.x * 1.1,
                                start.y - railForward.y * 4.0 + railUp.y * 1.1,
                                start.z - railForward.z * 4.0 + railUp.z * 1.1);
                    }
                    info.cancel();
                }
                return;
            }

            if (stack.is(ModItems.MONITOR.get()) && stack.getOrCreateTag().getBoolean("Using") && stack.getOrCreateTag().getBoolean("Linked")) {
                DroneEntity drone = EntityFindUtil.findDrone(player.level(), stack.getOrCreateTag().getString("LinkedDrone"));
                if (drone != null) {
                    boolean firstPerson = Minecraft.getInstance().options.getCameraType() == CameraType.FIRST_PERSON || Minecraft.getInstance().options.getCameraType() == CameraType.THIRD_PERSON_BACK;
                    if (firstPerson) {
                        Matrix4d transform = superbWarfare$getDroneTransform(drone, partialTicks);
                        double x0 = 0;
                        double y0 = 0.075;
                        double z0 = 0.18;

                        Vector4d worldPosition = superbWarfare$transformPosition(transform, x0, y0, z0);

                        setRotation(drone.getYaw(partialTicks), drone.getPitch(partialTicks));
                        setPosition(worldPosition.x, worldPosition.y, worldPosition.z);
                        info.cancel();
                    } else {
                        var rotation = drone.getCameraRotation(partialTicks, player, false, false);
                        if (rotation != null) {
                            setRotation(rotation.x, rotation.y);
                        }
                        var position = drone.getCameraPosition(partialTicks, player, false, false);
                        if (position != null) {
                            setPosition(position.x, position.y, position.z);
                        }

                        if (rotation != null || position != null) {
                            info.cancel();
                        }
                    }
                }
                return;
            }

            if (player.getVehicle() instanceof VehicleEntity vehicle) {
                var rotation = vehicle.getCameraRotation(partialTicks, player, ClientEventHandler.zoomVehicle, Minecraft.getInstance().options.getCameraType() == CameraType.FIRST_PERSON);
                if (rotation != null) {
                    setRotation(rotation.x, rotation.y);
                }
                var position = vehicle.getCameraPosition(partialTicks, player, ClientEventHandler.zoomVehicle, Minecraft.getInstance().options.getCameraType() == CameraType.FIRST_PERSON);
                if (position != null) {
                    setPosition(position.x, position.y, position.z);
                }

                if (rotation != null || position != null) {
                    info.cancel();
                }

            }
        }
    }

    @Unique
    private static Matrix4d superbWarfare$getDroneTransform(DroneEntity vehicle, float ticks) {
        Matrix4d transform = new Matrix4d();
        transform.translate(Mth.lerp(ticks, vehicle.xo, vehicle.getX()), Mth.lerp(ticks, vehicle.yo, vehicle.getY()), Mth.lerp(ticks, vehicle.zo, vehicle.getZ()));
        transform.rotate(Axis.YP.rotationDegrees(-vehicle.getYaw(ticks)));
        transform.rotate(Axis.XP.rotationDegrees(vehicle.getBodyPitch(ticks)));
        transform.rotate(Axis.ZP.rotationDegrees(vehicle.getRoll(ticks)));
        return transform;
    }

    @Unique
    private static Vector4d superbWarfare$transformPosition(Matrix4d transform, double x, double y, double z) {
        return transform.transform(new Vector4d(x, y, z, 1));
    }

    @Inject(method = "setup", at = @At("TAIL"))
    public void superbWarfare$setup(BlockGetter area, Entity entity, boolean thirdPerson, boolean inverseView, float tickDelta, CallbackInfo ci) {
        if (Minecraft.getInstance().options.getCameraType() == CameraType.THIRD_PERSON_BACK
                && entity instanceof Player player
                && player.getMainHandItem().getItem() instanceof GunItem
                && Math.max(ClientEventHandler.bowPullPos, ClientEventHandler.zoomPos) > 0
        ) {
            move(-getMaxZoom(-2.9 * Math.max(ClientEventHandler.bowPullPos, ClientEventHandler.zoomPos)), 0, -ClientEventHandler.cameraLocation * Math.max(ClientEventHandler.bowPullPos, ClientEventHandler.zoomPos));
            return;
        }

        if (!thirdPerson || !(entity.getVehicle() instanceof VehicleEntity vehicle)) return;

        var cameraPosition = vehicle.getThirdPersonCameraPosition();
        move(-getMaxZoom(cameraPosition.x()), cameraPosition.y(), cameraPosition.z());
    }

    /**
     * Wing Drone: камера вынесена на аппарат, а настоящий игрок-оператор стоит у пусковой. В виде от первого лица
     * Minecraft не рисует сущность камеры (если камера не "отдельная"), поэтому оператор был невидим. У FPV-дрона
     * монитор переключает вид на третье лицо, и оператор виден. Здесь то же самое достигается без смены вида:
     * пока включён подключённый монитор Wing Drone, камера считается отдельной, и игрок рисуется. Заодно прячется рука.
     */
    @Inject(method = "isDetached()Z", at = @At("HEAD"), cancellable = true)
    private void superbWarfare$wingDroneDetached(CallbackInfoReturnable<Boolean> cir) {
        if (WingDroneCameraClient.shouldRenderLocalOperator()) {
            cir.setReturnValue(true);
        }
    }

    @Shadow
    protected abstract void move(double x, double y, double z);

    @Shadow
    protected abstract double getMaxZoom(double desiredCameraDistance);
}