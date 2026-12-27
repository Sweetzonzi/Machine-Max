package io.github.sweetzonzi.machine_max.common.mech.ammo;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import java.util.List;

/** 弹链的不可变交付规格。库存、游标、回充相位都属于具体实例。 */
public record AmmoBeltSpec(@Nullable ResourceLocation containerId, String label,
                           List<AmmoBelt.PatternEntry> pattern, int length,
                           @Nullable AmmoBelt.Recharge recharge) implements Comparable<AmmoBeltSpec> {
    public AmmoBeltSpec {
        pattern = List.copyOf(pattern);
    }

    /** 保留原有菜单顺序，只有原先比较相等的不同规格才继续比较。 */
    @Override
    public int compareTo(AmmoBeltSpec other) {
        if (this == other) return 0;
        for (int i = 0; i < Math.min(pattern.size(), other.pattern.size()); i++) {
            var a = pattern.get(i);
            var b = other.pattern.get(i);
            int byAmmo = a.ammo().toString().compareTo(b.ammo().toString());
            if (byAmmo != 0) return byAmmo;
            int byCount = Integer.compare(a.count(), b.count());
            if (byCount != 0) return byCount;
        }
        int n = Integer.compare(pattern.size(), other.pattern.size());
        if (n == 0) n = Integer.compare(length, other.length);
        if (n == 0) n = label.compareTo(other.label);
        if (n == 0) n = Boolean.compare(recharge != null, other.recharge != null);
        if (n == 0 && containerId != other.containerId) {
            if (containerId == null) return -1;
            if (other.containerId == null) return 1;
            n = containerId.compareTo(other.containerId);
        }
        if (n == 0 && recharge != null) {
            n = Float.compare(recharge.regenPerMinute(), other.recharge.regenPerMinute());
            if (n == 0) n = Float.compare(recharge.regenDelay(), other.recharge.regenDelay());
            if (n == 0) n = Float.compare(recharge.energyCostPerRound(), other.recharge.energyCostPerRound());
        }
        return n;
    }
}
