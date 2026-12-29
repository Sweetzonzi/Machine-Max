package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.sound.ISoundSpreader;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.sounds.SoundSource;

import java.util.Arrays;

/** 一次装配体结算内保序的表现。主线程构造，移交编码器后只读。 */
public sealed interface WeaponEvent {
    int part();
    int index();
    void write(FriendlyByteBuf buf);

    /** 连续开火段。只在同一段首次遇到混装时分配弹序。 */
    final class Fire implements WeaponEvent {
        private final int part, index;
        int count, firstType;
        /** 零表示本管额定射速，只有降速段需要额外传值。 */
        float rpm;
        private int[] types;
        boolean stop;
        int stationPart = -1, stationIndex;
        long firstShot, burst;

        Fire(int part, int index) {
            this.part = part;
            this.index = index;
        }

        public int part() { return part; }
        public int index() { return index; }

        void append(int type) {
            if (count == 0) firstType = type;
            if (types == null && type != firstType) {
                types = new int[Math.max(8, count + 1)];
                Arrays.fill(types, 0, count, firstType);
            }
            if (types != null) {
                if (count == types.length) types = Arrays.copyOf(types, count * 2);
                types[count] = type;
            }
            count++;
        }

        int type(int i) { return types == null ? firstType : types[i]; }

        @Override
        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(part);
            buf.writeVarInt(index);
            buf.writeByte((count > 0 && types == null ? 1 : 0) | (stop ? 2 : 0)
                    | (stationPart >= 0 ? 4 : 0) | (rpm != 0 ? 8 : 0));
            buf.writeVarInt(count);
            if (count == 0) return;
            if (rpm != 0) buf.writeFloat(rpm);
            if (types == null) buf.writeVarInt(firstType);
            else for (int i = 0; i < count; i++) buf.writeVarInt(types[i]);
            if (stationPart >= 0) {
                buf.writeVarInt(stationPart);
                buf.writeVarInt(stationIndex);
                buf.writeVarLong(firstShot);
                buf.writeVarLong(burst);
            }
        }

        boolean valid(LauncherSubsystem tube, SubsystemController controller, int previous) {
            float rated = tube.attr.staticAttribute.getBreech().fireRate();
            if (rpm > rated) return false;
            long interval = FirePhase.intervalUFor(rated);
            if (previous < 0 || (count > 0 && (interval <= 0
                    || (long) previous + count > 1 + (FirePhase.TICK_UNITS - 1) / interval))) return false;
            if (stationPart >= 0 && (!tube.hasRecoil()
                    || !(controller.resolve(stationPart, stationIndex) instanceof WeaponControllerSubsystem))) return false;
            for (int i = 0; i < (types == null ? Math.min(count, 1) : count); i++)
                if (!(ProjectileType.get(controller.level, ProjectileTablePayload.key(type(i))) instanceof BallisticProjectileType))
                    throw new IllegalArgumentException("缺少开火弹种 " + type(i));
            return true;
        }
    }

    /** 装填声标。人工段可在管上播放装弹机定义的声音。 */
    record Mark(int part, int index, ReloadJob.Stage stage, int marker, int sourcePart, int sourceIndex)
            implements WeaponEvent {
        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(part);
            buf.writeVarInt(index);
            buf.writeByte(sourcePart < 0 ? 128 : 129);
            buf.writeByte(stage.ordinal());
            buf.writeVarInt(marker);
            if (sourcePart >= 0) {
                buf.writeVarInt(sourcePart);
                buf.writeVarInt(sourceIndex);
            }
        }

        boolean apply(SubsystemController controller, boolean play) {
            var owner = controller.resolve(part, index);
            var source = sourcePart < 0 ? owner : controller.resolve(sourcePart, sourceIndex);
            if (!(source instanceof ISoundSpreader sound)) return false;
            var markers = owner instanceof AmmoLoaderSubsystem loader ? loader.markers(stage)
                    : owner instanceof LauncherSubsystem tube && stage == ReloadJob.Stage.HUMAN ? tube.humanMarkers : null;
            if (markers == null || marker < 0 || marker >= markers.size()) return false;
            if (play) sound.playSpreadingSound(markers.get(marker).getValue(), SoundSource.NEUTRAL);
            return true;
        }
    }

    /**
     * 网络线程只读数字。每管预算与跨对象引用由客户端主线程统一校验。
     * @param buf 装配体批次中的事件段
     * @return 一段开火或一个装填声标
     */
    static WeaponEvent read(FriendlyByteBuf buf) {
        int part = buf.readVarInt(), index = buf.readVarInt(), flags = buf.readUnsignedByte();
        if (part < 0 || index < 0) throw new IllegalArgumentException("无效子系统地址");
        if (flags == 128 || flags == 129) {
            int stage = buf.readUnsignedByte(), marker = buf.readVarInt();
            int source = flags == 129 ? buf.readVarInt() : -1;
            if (stage > 1 || marker < 0 || flags == 129 && source < 0) throw new IllegalArgumentException("无效装填声标");
            return new Mark(part, index, stage == 0 ? ReloadJob.Stage.HUMAN : ReloadJob.Stage.MACHINE,
                    marker, source, flags == 129 ? buf.readVarInt() : -1);
        }
        Fire fire = new Fire(part, index);
        int n = fire.count = buf.readVarInt();
        if (flags > 15 || n < 0 || n > FirePhase.TICK_UNITS || n == 0 && flags != 2)
            throw new IllegalArgumentException("开火段标志或发数无效");
        fire.stop = (flags & 2) != 0;
        if (n == 0) return fire;
        if ((flags & 8) != 0) {
            fire.rpm = buf.readFloat();
            if (FirePhase.intervalUFor(fire.rpm) == 0) throw new IllegalArgumentException("无效开火射速");
        }
        if ((flags & 1) != 0) {
            fire.firstType = buf.readVarInt();
            if (fire.firstType <= 0) throw new IllegalArgumentException("空弹种");
        } else {
            if (n > buf.readableBytes()) throw new IllegalArgumentException("弹序长度越界");
            fire.types = new int[n];
            for (int i = 0; i < n; ++i) {
                fire.types[i] = buf.readVarInt();
                if (fire.types[i] <= 0) throw new IllegalArgumentException("空弹种");
            }
            fire.firstType = fire.types[0];
        }
        if ((flags & 4) != 0) {
            fire.stationPart = buf.readVarInt();
            fire.stationIndex = buf.readVarInt();
            fire.firstShot = buf.readVarLong();
            fire.burst = buf.readVarLong();
            if (fire.stationPart < 0 || fire.stationIndex < 0 || fire.firstShot < 1 || fire.burst < 0
                    || fire.firstShot > Long.MAX_VALUE - (n - 1) || fire.burst > Long.MAX_VALUE - (n - 1))
                throw new IllegalArgumentException("后坐参数越界");
        }
        return fire;
    }
}
