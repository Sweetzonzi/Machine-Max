package io.github.sweetzonzi.machine_max.client.event;

import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ViewportEvent;
import org.jetbrains.annotations.Nullable;

@Setter
@Getter
public class ComputeCameraPosEvent extends ViewportEvent {
    private Vec3 cameraPos;
    /** 本帧接管机位的本地武器宿主。未指定时镜头不跟随武器后坐。 */
    @Nullable private IWeaponControlHost recoilHost;

    public ComputeCameraPosEvent(Camera camera, float partialTick) {
        super(Minecraft.getInstance().gameRenderer, camera, partialTick);
        cameraPos = camera.getPosition();
    }

}
