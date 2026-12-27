package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBeltSpec;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static net.minecraft.network.codec.ByteBufCodecs.VAR_INT;

/** 膛与弹链是两个独立库存。客户端只能整批覆盖显示值。 */
public final class LauncherAmmo {
    private final LauncherSubsystem tube;
    BallisticProjectileType chamberedType;
    AmmoBelt loadedBelt;

    LauncherAmmo(LauncherSubsystem tube) {
        this.tube = tube;
    }

    /** 同规格连射只更新这几个整数。 */
    public record State(boolean loaded, boolean locked, int remaining, int chamber, int ready) {
        static final State EMPTY = new State(false, false, 0, 0, 0);
        public static final StreamCodec<ByteBuf, State> CODEC = StreamCodec.of(State::write, State::read);

        private static void write(ByteBuf buf, State state) {
            buf.writeByte((state.loaded ? 1 : 0) | (state.locked ? 2 : 0)
                    | (state.ready == state.chamber ? 4 : 0));
            if (state.loaded) VAR_INT.encode(buf, state.remaining);
            VAR_INT.encode(buf, state.chamber);
            if (state.ready != state.chamber) VAR_INT.encode(buf, state.ready);
        }

        private static State read(ByteBuf buf) {
            int flags = buf.readUnsignedByte();
            boolean loaded = (flags & 1) != 0;
            int count = loaded ? VAR_INT.decode(buf) : 0;
            int chamber = VAR_INT.decode(buf);
            int ready = (flags & 4) != 0 ? chamber : VAR_INT.decode(buf);
            if (flags > 7 || count < 0 || chamber < 0 || ready < 0 || ((flags & 2) != 0 && ready != 0))
                throw new IllegalArgumentException("发射器库存越界");
            return new State(loaded, (flags & 2) != 0, count, chamber, ready);
        }
    }

    /** 优先引用架的定义。已脱离供给架时只传显示所需的弹序，容器标识留在服务端。 */
    public static final class Display {
        static final Display EMPTY = new Display(AmmoRef.NONE);
        public static final StreamCodec<ByteBuf, Display> CODEC = StreamCodec.of(Display::write, Display::read);

        final AmmoRef ref;
        private final String label;
        private final int length;
        private final int[] pattern;
        private final AmmoBelt.Recharge recharge;
        private AmmoBeltSpec resolved;

        Display(AmmoRef ref) {
            this(ref, "", 0, null, null);
        }

        private Display(AmmoRef ref, String label, int length, int[] pattern, AmmoBelt.Recharge recharge) {
            this.ref = ref;
            this.label = label;
            this.length = length;
            this.pattern = pattern;
            this.recharge = recharge;
        }

        static Display detached(AmmoBeltSpec spec) {
            int[] pattern = new int[spec.pattern().size() * 2];
            int i = 0;
            for (var entry : spec.pattern()) {
                pattern[i++] = ProjectileTablePayload.id(entry.ammo());
                pattern[i++] = entry.count();
            }
            return new Display(AmmoRef.NONE, spec.label(), spec.length(), pattern, spec.recharge());
        }

        /** 收包时映射表可能尚在主线程队列中。按批次顺序首次校验时再查表，普通库存增量复用结果。 */
        @Nullable AmmoBeltSpec resolve(SubsystemController controller) {
            if (!ref.isNone()) {
                if (controller.resolve(ref.subPartId(), ref.subsystemIndex()) instanceof IAmmoSupplier supplier
                        && supplier.getDeliverySpec() != null) return supplier.getDeliverySpec().spec();
                return null;
            }
            if (pattern == null || resolved != null) return resolved;
            var entries = new ArrayList<AmmoBelt.PatternEntry>(pattern.length / 2);
            for (int i = 0; i < pattern.length; i += 2)
                entries.add(new AmmoBelt.PatternEntry(ProjectileTablePayload.key(pattern[i]), pattern[i + 1]));
            var spec = new AmmoBeltSpec(null, label, entries, length, recharge);
            if (AmmoBelt.check(new AmmoBelt(spec, length)) != null) throw new IllegalArgumentException("弹链规格非法");
            return resolved = spec;
        }

        private static void write(ByteBuf buf, Display value) {
            if (!value.ref.isNone()) {
                buf.writeByte(1);
                AmmoRef.STREAM_CODEC.encode(buf, value.ref);
                return;
            }
            buf.writeByte(value.pattern == null ? 0 : 2);
            if (value.pattern == null) return;
            ByteBufCodecs.STRING_UTF8.encode(buf, value.label);
            VAR_INT.encode(buf, value.length);
            VAR_INT.encode(buf, value.pattern.length / 2);
            for (int v : value.pattern) VAR_INT.encode(buf, v);
            var r = value.recharge;
            buf.writeBoolean(r != null);
            if (r != null) buf.writeFloat(r.regenPerMinute()).writeFloat(r.regenDelay()).writeFloat(r.energyCostPerRound());
        }

        private static Display read(ByteBuf buf) {
            int mode = buf.readUnsignedByte();
            if (mode == 0) return EMPTY;
            if (mode == 1) return new Display(AmmoRef.STREAM_CODEC.decode(buf));
            if (mode != 2) throw new IllegalArgumentException("未知弹链显示模式");
            String label = ByteBufCodecs.STRING_UTF8.decode(buf);
            int length = VAR_INT.decode(buf);
            int n = VAR_INT.decode(buf);
            if (n <= 0 || n > AmmoBelt.MAX_PATTERN_ENTRIES) throw new IllegalArgumentException("弹序长度越界");
            int[] pattern = new int[n * 2];
            for (int i = 0; i < pattern.length; i++) pattern[i] = VAR_INT.decode(buf);
            var r = buf.readBoolean() ? new AmmoBelt.Recharge(buf.readFloat(), buf.readFloat(), buf.readFloat()) : null;
            return new Display(AmmoRef.NONE, label, length, pattern, r);
        }
    }

    /** 交付时保留独立膛内弹。确认新链合法以后才退回旧链。 */
    void deliver(IAmmoSupplier provider, AmmoBeltSpec spec, int count) {
        if (tube.singleRoundLoading()) {
            chamberedType = (BallisticProjectileType) AmmoBelt.resolve(tube.getLevel(), spec.pattern().getFirst().ammo());
            return;
        }
        if (loadedBelt != null && loadedBelt.remaining() > 0 && !tryReturn(provider, p -> p.returnBelt(loadedBelt)))
            MachineMax.LOGGER.warn("换装时无架接收旧弹链 {}", loadedBelt);
        loadedBelt = new AmmoBelt(spec, count);
        refillChamberFromBelt();
    }

    void refillChamberFromBelt() {
        AmmoBelt belt = loadedBelt;
        if (belt == null) return;
        if (belt.remaining() <= 0) {
            if (!belt.hasRecharge()) loadedBelt = null;
            return;
        }
        if (belt.hasRecharge() || chamberedType != null) return;

        ProjectileType next = AmmoBelt.resolve(tube.getLevel(), belt.nextRoundId());
        if (!(next instanceof BallisticProjectileType kinetic) || !tube.canAccept(next)) return;
        belt.consumeNext();
        chamberedType = kinetic;
    }

    @Nullable
    BallisticProjectileType peekRoundForShot() {
        if (chamberedType != null) return chamberedType;
        AmmoBelt belt = loadedBelt;
        if (belt == null || !belt.hasRecharge() || belt.remaining() <= 0) return null;
        return AmmoBelt.resolve(tube.getLevel(), belt.nextRoundId()) instanceof BallisticProjectileType kinetic
                ? kinetic : null;
    }

    @Nullable
    BallisticProjectileType takeRoundForShot() {
        BallisticProjectileType round = peekRoundForShot();
        if (round == null) return null;
        if (chamberedType != null) {
            chamberedType = null;
            return round;
        }
        AmmoBelt belt = loadedBelt;
        belt.consumeNext();
        belt.onShot();
        return round;
    }

    @Nullable
    BallisticProjectileType eject(@Nullable IAmmoSupplier preferred) {
        var round = chamberedType;
        chamberedType = null;
        if (round != null && round.getRegistryKey() != null && !tryReturn(preferred, p -> p.returnRound(round)))
            MachineMax.LOGGER.warn("Launcher {} 退膛的一发没有任何弹药架接收，按规则丢弃 {}", tube.name, round);
        return round;
    }

    private boolean tryReturn(@Nullable IAmmoSupplier preferred, java.util.function.Predicate<IAmmoSupplier> accept) {
        if (preferred != null && accept.test(preferred)) return true;
        Set<IAmmoSupplier> asked = new LinkedHashSet<>();
        if (preferred != null) asked.add(preferred);
        for (AmmoPath route : tube.getRoutes()) {
            IAmmoSupplier provider = route.provider();
            if (!asked.add(provider)) continue;
            if (accept.test(provider)) return true;
        }
        return false;
    }

}
