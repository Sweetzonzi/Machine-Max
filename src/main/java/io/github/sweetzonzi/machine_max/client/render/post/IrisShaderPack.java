package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.neoforged.fml.ModList;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/** Iris/Oculus 为可选客户端模组。只缓存 API 入口，每次查询当前视图实际使用的渲染管线。 */
public final class IrisShaderPack {
    private static final boolean INSTALLED = queryInstalled();

    private static boolean queryInstalled() {
        try {
            ModList modList = ModList.get();
            return modList != null && (modList.isLoaded("iris") || modList.isLoaded("oculus"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static BooleanSupplier active = bindBoolean("isShaderPackInUse", true,
            "Cannot query Iris shader pack state, disabling vanilla sky color correction");
    private static BooleanSupplier shadowPass = bindBoolean("isRenderingShadowPass", false,
            "Cannot query Iris shadow pass state, assuming non-shadow pass");

    private IrisShaderPack() {}

    public static boolean isInstalled() {
        return INSTALLED;
    }

    public static boolean isActive() {
        return active.getAsBoolean();
    }

    public static boolean isRenderingShadowPass() {
        return shadowPass.getAsBoolean();
    }

    private static BooleanSupplier bindBoolean(String methodName, boolean errorFallback, String warnMessage) {
        if (!INSTALLED) {
            return () -> false;
        }
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object iris = api.getMethod("getInstance").invoke(null);
            Method method = api.getMethod(methodName);
            BooleanSupplier[] ref = new BooleanSupplier[1];
            ref[0] = () -> {
                try {
                    return (boolean) method.invoke(iris);
                } catch (ReflectiveOperationException | LinkageError e) {
                    if ("isShaderPackInUse".equals(methodName)) {
                        active = () -> errorFallback;
                    } else {
                        shadowPass = () -> errorFallback;
                    }
                    MachineMax.LOGGER.warn(warnMessage, e);
                    return errorFallback;
                }
            };
            return ref[0];
        } catch (ClassNotFoundException absent) {
            return () -> false;
        } catch (ReflectiveOperationException | LinkageError e) {
            MachineMax.LOGGER.warn(warnMessage, e);
            return () -> errorFallback;
        }
    }
}
