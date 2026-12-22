package io.github.sweetzonzi.machine_max.network;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.SyncValueBuffer;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.SynchedEntityData;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SyncValueBuffer} 按 {@code (子零件, 子系统序号, 数据项)} 合并并保留最新值的纯单测
 * （从 SyncBoundaryGameTest 迁移）。
 */
class SyncValueBufferTest {

    private static final EntityDataSerializer<Float> FLOAT_SERIALIZER =
            EntityDataSerializer.forValueType(ByteBufCodecs.FLOAT);

    private static SynchedEntityData.DataValue<Float> floatValue(int dataItemId, float value) {
        return new SynchedEntityData.DataValue<>(dataItemId, FLOAT_SERIALIZER, value);
    }

    @Test
    void mergedValuesKeepOnlyLatestPerField() {
        int subPartId = 7;
        int firstIndex = 0;
        int dataItemId = 3;

        var stale = floatValue(dataItemId, 0.25f);
        var fresh = floatValue(dataItemId, 0.75f);

        SyncValueBuffer buffer = new SyncValueBuffer();
        buffer.merge(List.of(new SubsystemSyncPayload.Entry(subPartId, firstIndex, List.of(stale))));
        buffer.merge(List.of(new SubsystemSyncPayload.Entry(subPartId, firstIndex, List.of(fresh))));

        Map<SyncValueBuffer.EntryKey, SynchedEntityData.DataValue<?>> merged = new LinkedHashMap<>();
        buffer.forEach(merged::put);
        assertEquals(1, merged.size(), "同一字段合并后只应留一条");
        SyncValueBuffer.EntryKey key = merged.keySet().iterator().next();
        assertEquals(new SyncValueBuffer.EntryKey(subPartId, firstIndex, dataItemId), key, "合并键应带上完整身份");
        assertEquals(fresh.value(), merged.get(key).value(), "同一字段应保留后到的值");

        var otherFieldA = floatValue(3, 0.5f);
        var otherFieldB = floatValue(4, 1.0f);
        buffer.merge(List.of(new SubsystemSyncPayload.Entry(subPartId, 1, List.of(otherFieldA, otherFieldB))));

        Map<SyncValueBuffer.EntryKey, SynchedEntityData.DataValue<?>> mergedAgain = new LinkedHashMap<>();
        buffer.forEach(mergedAgain::put);
        assertEquals(3, mergedAgain.size(), "不同子系统与不同字段应各自保留");
        assertEquals(fresh.value(), mergedAgain.get(key).value());
        assertEquals(0.5f, mergedAgain.get(new SyncValueBuffer.EntryKey(subPartId, 1, 3)).value());
        assertEquals(1.0f, mergedAgain.get(new SyncValueBuffer.EntryKey(subPartId, 1, 4)).value());

        buffer.clear();
        assertTrue(buffer.isEmpty(), "落地完成后应清空待应用值表");
    }
}
