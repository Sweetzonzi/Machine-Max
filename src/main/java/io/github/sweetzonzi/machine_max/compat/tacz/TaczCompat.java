package io.github.sweetzonzi.machine_max.compat.tacz;

import net.neoforged.fml.ModList;

/**
 * TaCZ 兼容层的安装判定。
 *
 * <p>本类刻意不引用 TaCZ 的任何类型，连方法体里也没有：TaCZ 缺席时它照样能被加载，共通代码可以放心地
 * 调 {@link #isLoaded()}。带 TaCZ 类型的实现放在 {@link TaczGunKill}，只有判定为已安装时才会被加载——
 * 类加载会把整个类的方法一起校验，只要某个方法体里出现 TaCZ 类型，这个类就再也无法在缺席环境下加载。</p>
 *
 * <p>命中路由由 {@code EntityUtilMixin} 与 {@code EntityKineticBulletMixin} 实现，混入配置以
 * {@code required: false} + {@code injectors.defaultRequire: 0} 注册：TaCZ 缺席时目标类从不加载、
 * 混入自然不应用，TaCZ 版本漂移时退化为「兼容关闭」而不是启动失败。</p>
 */
public final class TaczCompat {

    /** TaCZ 的 mod id。 */
    public static final String MOD_ID = "tacz";

    private static volatile boolean checked = false;
    private static volatile boolean loaded = false;

    private TaczCompat() {
    }

    /**
     * TaCZ 是否已安装。首次调用后缓存结果：mod 集合在启动后不再变化。
     *
     * @return 已安装时为 true
     */
    public static boolean isLoaded() {
        if (!checked) {
            loaded = ModList.get().isLoaded(MOD_ID);
            checked = true;
        }
        return loaded;
    }
}
