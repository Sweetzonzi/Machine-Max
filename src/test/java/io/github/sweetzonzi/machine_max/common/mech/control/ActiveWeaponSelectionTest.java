package io.github.sweetzonzi.machine_max.common.mech.control;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.network.payload.WeaponSelectionPayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第一层控制组频道声明序与第二层武器选择载荷线格式契约。
 *
 * <p>默认单选首台候选武器依赖频道声明序在 JSON 解码、构造、合并及网络同步全链路上保序；
 * 同步载荷 {@link WeaponSelectionPayload} 的解码上限同样作为硬边界在此固定。</p>
 */
class ActiveWeaponSelectionTest {

    @Test
    void controlGroupPreservesChannelDeclarationOrderAcrossJsonMergeAndStream() {
        String json = """
                {
                  "name": "controlGroup.test.gunner",
                  "control_mode": "ground",
                  "main_weapon_targets": {
                    "z_first_gun": ["global"],
                    "a_second_missile": ["global"],
                    "m_third_rocket": ["global"]
                  },
                  "secondary_weapon_targets": {
                    "sec_b_coax": ["global"],
                    "sec_a_crows": ["global"]
                  },
                  "priorities": {
                    "a_second_missile": 2,
                    "z_first_gun": 1
                  }
                }
                """;
        ControlGroup decoded = ControlGroup.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        assertEquals(List.of("z_first_gun", "a_second_missile", "m_third_rocket"),
                new ArrayList<>(decoded.mainWeaponTargets.keySet()),
                "JSON 解码后的主武器频道必须保留声明顺序");
        assertEquals(List.of("sec_b_coax", "sec_a_crows"),
                new ArrayList<>(decoded.secondaryWeaponTargets.keySet()),
                "JSON 解码后的副武器频道必须保留声明顺序");

        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ControlGroup.STREAM_CODEC.encode(buf, decoded);
            ControlGroup streamDecoded = ControlGroup.STREAM_CODEC.decode(buf);
            assertEquals(List.of("z_first_gun", "a_second_missile", "m_third_rocket"),
                    new ArrayList<>(streamDecoded.mainWeaponTargets.keySet()),
                    "网络同步后的主武器频道必须保留声明顺序");
            assertEquals(List.of("sec_b_coax", "sec_a_crows"),
                    new ArrayList<>(streamDecoded.secondaryWeaponTargets.keySet()),
                    "网络同步后的副武器频道必须保留声明顺序");
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }

        Map<String, List<String>> subMain = new LinkedHashMap<>();
        subMain.put("sub_extra_main", List.of("global"));
        ControlGroup sub = new ControlGroup("controlGroup.test.sub", ControlMode.INHERIT,
                Map.of(), Map.of(), Map.of(), subMain, Map.of(), List.of());
        ControlGroupSet set = new ControlGroupSet(decoded, List.of(sub), List.of(), 0);
        assertEquals(List.of("z_first_gun", "a_second_missile", "m_third_rocket", "sub_extra_main"),
                new ArrayList<>(set.getMergedMainWeaponTargets().keySet()),
                "控制组合并后必须先按 base 声明序，再按子组声明序排列");
    }

    @Test
    void fourSlotWeaponTargetsDecodePreserveOrderAndRejectAliasCollision() {
        String json = """
                {
                  "name": "controlGroup.test.mecha",
                  "control_mode": "mech",
                  "weapon_1_targets": { "hand_r_a": ["global"], "hand_r_b": ["global"] },
                  "weapon_2_targets": { "hand_l": ["global"] },
                  "weapon_3_targets": { "shoulder_l": ["global"] },
                  "weapon_4_targets": { "shoulder_r": ["global"] }
                }
                """;
        ControlGroup decoded = ControlGroup.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        assertEquals(List.of("hand_r_a", "hand_r_b"),
                new ArrayList<>(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_1).keySet()));
        assertEquals(List.of("hand_l"),
                new ArrayList<>(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_2).keySet()));
        assertEquals(List.of("shoulder_l"),
                new ArrayList<>(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_3).keySet()));
        assertEquals(List.of("shoulder_r"),
                new ArrayList<>(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_4).keySet()));
        assertSame(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_1), decoded.mainWeaponTargets);
        assertSame(decoded.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_2), decoded.secondaryWeaponTargets);

        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ControlGroup.STREAM_CODEC.encode(buf, decoded);
            ControlGroup roundTrip = ControlGroup.STREAM_CODEC.decode(buf);
            assertEquals(List.of("shoulder_l"),
                    new ArrayList<>(roundTrip.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_3).keySet()));
            assertEquals(List.of("shoulder_r"),
                    new ArrayList<>(roundTrip.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_4).keySet()));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }

        String colliding = """
                {
                  "name": "controlGroup.test.bad",
                  "weapon_1_targets": { "a": ["global"] },
                  "main_weapon_targets": { "b": ["global"] }
                }
                """;
        assertTrue(ControlGroup.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(colliding)).isError(),
                "同一控制组混写 weapon_1_targets 与 main_weapon_targets 必须解码失败");

        String colliding2 = """
                {
                  "name": "controlGroup.test.bad2",
                  "weapon_2_targets": { "a": ["global"] },
                  "secondary_weapon_targets": { "b": ["global"] }
                }
                """;
        assertTrue(ControlGroup.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(colliding2)).isError(),
                "同一控制组混写 weapon_2_targets 与 secondary_weapon_targets 必须解码失败");
    }

    @Test
    void weaponSelectionPayloadRoundTripsAllFourSlots() {
        var snapshot = new ActiveWeaponSelection.WireSnapshot(
                List.of(
                        new ActiveWeaponSelection.SlotSnapshot(List.of(new ActiveWeaponSelection.TargetRef(101, 2)), false),
                        new ActiveWeaponSelection.SlotSnapshot(List.of(), true),
                        new ActiveWeaponSelection.SlotSnapshot(List.of(new ActiveWeaponSelection.TargetRef(102, 1)), false),
                        new ActiveWeaponSelection.SlotSnapshot(List.of(
                                new ActiveWeaponSelection.TargetRef(103, 0),
                                new ActiveWeaponSelection.TargetRef(104, 0)
                        ), false)
                ),
                List.of(new ActiveWeaponSelection.BeltSelection(new ActiveWeaponSelection.TargetRef(101, 2), new AmmoRef(102, 1))),
                Map.of(new ActiveWeaponSelection.TargetRef(101, 2), 300.5f, new ActiveWeaponSelection.TargetRef(104, 0), 250f),
                Map.of(new ActiveWeaponSelection.TargetRef(104, 0), "fire_mode.machine_max.single")
        );
        WeaponSelectionPayload payload = new WeaponSelectionPayload(77, 3, snapshot);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            WeaponSelectionPayload.STREAM_CODEC.encode(buf, payload);
            WeaponSelectionPayload decoded = WeaponSelectionPayload.STREAM_CODEC.decode(buf);
            assertEquals(payload, decoded);
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test
    void weaponSelectionPayloadRoundTripsEveryField() {
        var snapshot = new ActiveWeaponSelection.WireSnapshot(
                List.of(new ActiveWeaponSelection.TargetRef(101, 2), new ActiveWeaponSelection.TargetRef(101, 5)),
                false,
                List.of(),
                true,
                List.of(new ActiveWeaponSelection.BeltSelection(new ActiveWeaponSelection.TargetRef(101, 2), new AmmoRef(102, 1)))
        );
        WeaponSelectionPayload payload = new WeaponSelectionPayload(77, 3, snapshot);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            WeaponSelectionPayload.STREAM_CODEC.encode(buf, payload);
            WeaponSelectionPayload decoded = WeaponSelectionPayload.STREAM_CODEC.decode(buf);
            assertEquals(payload, decoded);
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test
    void wireSnapshotDecoderRejectsOversizedEntryList() {
        List<ActiveWeaponSelection.TargetRef> refs = new ArrayList<>();
        for (int i = 0; i <= ActiveWeaponSelection.WireSnapshot.MAX_WIRE_ENTRIES; i++) {
            refs.add(new ActiveWeaponSelection.TargetRef(i, 0));
        }
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeVarInt(refs.size());
            for (ActiveWeaponSelection.TargetRef ref : refs) {
                ActiveWeaponSelection.TargetRef.STREAM_CODEC.encode(buf, ref);
            }
            buf.writeBoolean(false);
            buf.writeVarInt(0);
            buf.writeBoolean(false);
            buf.writeVarInt(0);
            assertThrows(DecoderException.class,
                    () -> ActiveWeaponSelection.WireSnapshot.STREAM_CODEC.decode(buf),
                    "超出 MAX_WIRE_ENTRIES 的载荷必须被解码端直接拒绝");
        } finally {
            buf.release();
        }
    }
}
