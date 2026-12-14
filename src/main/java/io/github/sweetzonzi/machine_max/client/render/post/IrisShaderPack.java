package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/** Iris 为可选客户端模组。只缓存 API 入口，每次查询当前视图实际使用的渲染管线。 */
final class IrisShaderPack {
    private static BooleanSupplier active = bind();

    private IrisShaderPack() {}

    static boolean isActive() {
        return active.getAsBoolean();
    }

    private static BooleanSupplier bind() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object iris = api.getMethod("getInstance").invoke(null);
            Method inUse = api.getMethod("isShaderPackInUse");
            return () -> {
                try {
                    return (boolean) inUse.invoke(iris);
                } catch (ReflectiveOperationException | LinkageError e) {
                    active = fallback(e);
                    return true;
                }
            };
        } catch (ClassNotFoundException absent) {
            return () -> false;
        } catch (ReflectiveOperationException | LinkageError e) {
            return fallback(e);
        }
    }

    private static BooleanSupplier fallback(Throwable error) {
        MachineMax.LOGGER.warn("Cannot query Iris shader pack state, disabling vanilla sky color correction", error);
        return () -> true;
    }
}
