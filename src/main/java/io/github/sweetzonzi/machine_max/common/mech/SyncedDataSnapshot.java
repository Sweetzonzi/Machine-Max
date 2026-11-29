package io.github.sweetzonzi.machine_max.common.mech;

import net.minecraft.network.syncher.SynchedEntityData;

import java.util.ArrayList;
import java.util.List;

public final class SyncedDataSnapshot {
    private SyncedDataSnapshot() {}

    /**
     * 持有同步表的主线程：读取全部字段的当前值，不消费脏标记。
     * 默认值也要发送，以覆盖缓存副本中可能保留的非默认值。
     *
     * @param data 待采样的同步表
     * @return 按字段 ID 排列的值列表；没有已定义字段时返回空列表
     */
    public static List<SynchedEntityData.DataValue<?>> allValues(SynchedEntityData data) {
        List<SynchedEntityData.DataValue<?>> result = new ArrayList<>(data.itemsById.length);
        for (var item : data.itemsById) {
            if (item != null) result.add(item.value());
        }
        return result;
    }
}
