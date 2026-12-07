package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.network.payload.AiRelationsEditPayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounterException;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.codec.ByteBufCodecs;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicAiRelationsNetworkTest {
    @Test
    void cancellationInheritanceAndAnEmptyTableRoundTripSeparately() {
        UUID session = UUID.randomUUID();
        var cancel = AiRelationsEditPayload.close(3, session);
        var inherit = new AiRelationsEditPayload(3, session, Optional.of(Settings.INHERIT), Optional.empty());
        var custom = new Settings(new AiOrient(Optional.of(List.of())), Optional.of(30f), Optional.of(new FireAllocationAttr(5, 10)),
                Optional.of(TargetScoreTable.EMPTY), Optional.of(-1));
        var empty = new AiRelationsEditPayload(3, session, Optional.of(custom), Optional.empty());
        var disable = new AiRelationsEditPayload(3, session, Optional.empty(), Optional.of(false));
        assertNotEquals(cancel, inherit);
        assertNotEquals(inherit, empty);
        assertNotEquals(disable, cancel);
        for (var message : List.of(cancel, inherit, empty, disable)) {
            var buf = Unpooled.buffer();
            try {
                AiRelationsEditPayload.STREAM_CODEC.encode(buf, message);
                assertEquals(message, AiRelationsEditPayload.STREAM_CODEC.decode(buf));
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }
        }
    }

    @Test
    void storesExplicitEmptyAndOffSeparateFromInheritance() {
        var custom = new Settings(AiOrient.EMPTY, Optional.empty(), Optional.empty(),
                Optional.of(TargetScoreTable.EMPTY), Optional.of(-1));
        var encoded = (CompoundTag) Settings.CODEC.encodeStart(NbtOps.INSTANCE, custom).getOrThrow();
        assertTrue(encoded.contains("target_scores_override"));
        assertEquals(-1, encoded.getInt("retarget_interval_ticks_override"));
        assertEquals(custom, Settings.decodeTag(encoded, null).orElseThrow());
        assertEquals(Settings.INHERIT, Settings.decodeTag(new CompoundTag(), null).orElseThrow());
    }

    @Test
    void badNewFieldsAreRejectedInSyncAndDroppedIndividuallyInSaves() {
        var good = new Settings(new AiOrient(Optional.of(List.of())), Optional.of(24f), Optional.empty(),
                Optional.of(TargetScoreTable.EMPTY), Optional.of(20));
        var encoded = (CompoundTag) Settings.CODEC.encodeStart(NbtOps.INSTANCE, good).getOrThrow();
        var badScore = encoded.copy();
        badScore.putString("target_scores_override", "not a list");
        assertTrue(Settings.decodeTag(badScore, null).isEmpty());
        var dropped = new ArrayList<String>();
        assertEquals(new Settings(good.rules(), good.engageRange(), good.fireAllocation(), Optional.empty(), Optional.of(20)),
                Settings.decodeTag(badScore, dropped::add).orElseThrow());
        assertEquals(List.of("target_scores_override"), dropped);

        var badTicks = encoded.copy();
        badTicks.putDouble("retarget_interval_ticks_override", 2.5);
        assertTrue(Settings.decodeTag(badTicks, null).isEmpty());
        dropped.clear();
        assertEquals(new Settings(good.rules(), good.engageRange(), good.fireAllocation(), good.targetScores(), Optional.empty()),
                Settings.decodeTag(badTicks, dropped::add).orElseThrow());
        assertEquals(List.of("retarget_interval_ticks_override"), dropped);
    }

    @Test
    void sendsMaximumTableWithNestedConditionsThroughSettingsAndSubmit() {
        // 16 groups of 13 nodes plus 48 single leaves fill the 256-node budget with 64 rules.
        // Supplementary characters also exercise the larger NBT modified-UTF representation.
        var leaf = new TargetScoreRule.LeafCondition(new TargetRelationRule.TeamSelector("\ud83d\ude00".repeat(64)));
        var branch = new TargetScoreRule.AndCondition(List.of(
                new TargetScoreRule.OrCondition(Collections.nCopies(5, leaf)),
                new TargetScoreRule.OrCondition(Collections.nCopies(5, leaf))));
        var rules = new ArrayList<TargetScoreRule>();
        for (int i = 0; i < TargetScoreTable.MAX_RULES; i++) {
            rules.add(new TargetScoreRule(TargetScoreRule.Operation.ADD, Optional.of(i < 16 ? branch : leaf),
                    new TargetScoreRule.ConstantTerm(10)));
        }
        var expected = new Settings(AiOrient.EMPTY, Optional.empty(), Optional.empty(),
                Optional.of(new TargetScoreTable(rules)), Optional.of(1200));
        assertTrue(expected.fitsTargeting());
        var buf = Unpooled.buffer();
        try {
            Settings.STREAM_CODEC.encode(buf, expected);
            assertEquals(expected, Settings.STREAM_CODEC.decode(buf));
            var payload = new AiRelationsEditPayload(3, UUID.randomUUID(), Optional.of(expected), Optional.empty());
            AiRelationsEditPayload.STREAM_CODEC.encode(buf, payload);
            assertEquals(payload, AiRelationsEditPayload.STREAM_CODEC.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test
    void scoreFrameRejectsOverLimitBeforeReadingNbt() {
        var buf = Unpooled.buffer();
        try {
            AiOrient.STREAM_CODEC.encode(buf, AiOrient.EMPTY);
            buf.writeBoolean(false); // engageRange
            buf.writeBoolean(false); // fireAllocation
            buf.writeBoolean(true); // targetScores
            ByteBufCodecs.VAR_INT.encode(buf, TargetScoreTable.MAX_TRANSPORT_BYTES + 1);
            assertThrows(DecoderException.class, () -> Settings.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void readsLegacyOverridesAndKeepsIndependentInheritance() {
        var emptyRules = new AiOrient(Optional.of(List.of()));
        var legacy = new CompoundTag();
        legacy.put("target_relations_override", AiOrient.CODEC.encodeStart(NbtOps.INSTANCE, emptyRules).getOrThrow());
        assertEquals(new Settings(emptyRules, Optional.empty(), Optional.empty()), Settings.CODEC.parse(NbtOps.INSTANCE, legacy).getOrThrow());

        var distanceOnly = new Settings(AiOrient.EMPTY, Optional.of(24f), Optional.empty());
        var encoded = Settings.CODEC.encodeStart(NbtOps.INSTANCE, distanceOnly).getOrThrow();
        assertEquals(distanceOnly, Settings.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow());
        var continuous = new Settings(AiOrient.EMPTY, Optional.empty(), Optional.of(FireAllocationAttr.DEFAULT));
        assertEquals(continuous, Settings.CODEC.parse(NbtOps.INSTANCE,
                Settings.CODEC.encodeStart(NbtOps.INSTANCE, continuous).getOrThrow()).getOrThrow());
    }

    @Test
    void rejectsRangesOutsideSensorAndInvalidFireCycles() {
        var maximum = new Settings(AiOrient.EMPTY, Optional.of(32f), Optional.empty());
        assertTrue(maximum.fitsEngagement(32f));
        assertFalse(maximum.fitsEngagement(31f));
        for (float range : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertFalse(new Settings(AiOrient.EMPTY, Optional.of(range), Optional.empty()).fitsEngagement(32f));
        }
        assertTrue(new Settings(AiOrient.EMPTY, Optional.empty(), Optional.of(FireAllocationAttr.DEFAULT)).fitsEngagement(32f));
        assertTrue(new Settings(AiOrient.EMPTY, Optional.empty(), Optional.of(new FireAllocationAttr(1, FireAllocationAttr.MAX_TICKS))).fitsEngagement(32f));
        assertFalse(new Settings(AiOrient.EMPTY, Optional.empty(), Optional.of(new FireAllocationAttr(1, 0))).fitsEngagement(32f));
        assertFalse(new Settings(AiOrient.EMPTY, Optional.empty(), Optional.of(new FireAllocationAttr(1, FireAllocationAttr.MAX_TICKS + 1))).fitsEngagement(32f));
    }

    @Test
    void reusesPackRuleShapeAndPreservesOrder() {
        var orient = AiOrient.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"target_relations":[
                  {"type":"team","name":"red","relation":"friendly"},
                  {"type":"entity_type","id":"minecraft:player","relation":"neutral"},
                  {"type":"entity_type_tag","id":"minecraft:skeletons","relation":"hostile"},
                  {"type":"hostility","value":"passive","relation":"unknown"},
                  {"type":"any","relation":"neutral"}
                ]}
                """)).getOrThrow();
        assertEquals(List.of(TargetRelationRule.Selector.Type.TEAM, TargetRelationRule.Selector.Type.ENTITY_TYPE,
                TargetRelationRule.Selector.Type.ENTITY_TYPE_TAG, TargetRelationRule.Selector.Type.HOSTILITY,
                TargetRelationRule.Selector.Type.ANY), orient.targetRelations().orElseThrow().stream()
                .map(rule -> rule.selector().type()).toList());
        assertEquals(orient, roundTrip(orient));
    }

    @Test
    void rejectsWrongRuleShapeAndBoundsNbtDecoding() {
        var buf = Unpooled.buffer();
        try {
            var tag = new CompoundTag();
            tag.putString("target_relations", "not a table");
            ByteBufCodecs.COMPOUND_TAG.encode(buf, tag);
            assertThrows(DecoderException.class, () -> AiOrient.STREAM_CODEC.decode(buf));

            buf.clear();
            tag.putByteArray("target_relations", new byte[128 * 1024]);
            ByteBufCodecs.COMPOUND_TAG.encode(buf, tag);
            assertThrows(NbtAccounterException.class, () -> AiOrient.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void keepsEditLimitsSeparateFromRuleCodec() {
        var rule = new TargetRelationRule(TargetRelation.NEUTRAL, new TargetRelationRule.TeamSelector("a".repeat(256)));
        var atLimit = new AiOrient(Optional.of(Collections.nCopies(AiOrient.MAX_EDIT_ROWS, rule)));
        assertTrue(atLimit.fitsEditLimits());
        assertEquals(atLimit, roundTrip(atLimit));

        var tooMany = new AiOrient(Optional.of(Collections.nCopies(AiOrient.MAX_EDIT_ROWS + 1, rule)));
        var large = new TargetRelationRule(TargetRelation.NEUTRAL, new TargetRelationRule.TeamSelector("\u4e2d".repeat(86)));
        assertFalse(tooMany.fitsEditLimits());
        assertFalse(new AiOrient(Optional.of(List.of(large))).fitsEditLimits());
        assertTrue(AiOrient.CODEC.encodeStart(JsonOps.INSTANCE, tooMany).result().isPresent());
    }

    private static AiOrient roundTrip(AiOrient orient) {
        var buf = Unpooled.buffer();
        try {
            AiOrient.STREAM_CODEC.encode(buf, orient);
            return AiOrient.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }
}
