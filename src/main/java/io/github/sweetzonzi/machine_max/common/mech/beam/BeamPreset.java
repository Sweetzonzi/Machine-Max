package io.github.sweetzonzi.machine_max.common.mech.beam;

/**
 * 光束系统的预设表：覆盖脉冲、爆发、持续切割与波能脉冲四种模式。
 */
public enum BeamPreset {
    PULSE(
            "脉冲激光",
            "右键点射",
            0xFF2222,
            0xFFEEEE,
            0xFF1100,
            0.24f,
            0.24f,
            false,
            8f,
            0f,
            5f,
            0.32f,
            1.0f,
            0.70f,
            3.0f,
            0.14f,
            1.0f,
            0.65f,
            1.4f,
            1.8f,
            4,
            1.9f,
            0.045f,
            0,
            1.0f,
            0.025f,
            0f,
            0f,
            0f,
            0f,
            0,
            96.0,
            10.0f,
            0.22,
            true,
            4,
            22.0f,
            6.0f,
            140.0f,
            25.0f,
            0.5f,
            0.0f,
            0.30f,
            1.5f,
            0.14f,
            55.0,
            0.05f,
            10.0f,
            26.0f,
            6.0f,
            42.0f,
            8
    ),
    BURST(
            "爆发光束",
            "右键触发 2.5s 爆发",
            0x7755FF,
            0xFFFFFF,
            0x3322FF,
            0.30f,
            0.30f,
            false,
            3.5f,
            1.0f,
            4.0f,
            0.32f,
            1.0f,
            0.74f,
            2.9f,
            0.18f,
            1.0f,
            0.90f,
            1.8f,
            2.2f,
            5,
            1.85f,
            0.045f,
            2,
            1.25f,
            0.025f,
            7.0f,
            3.2f,
            0.06f,
            16.0f,
            50,
            88.0,
            8.0f,
            0.28,
            true,
            4,
            9.0f,
            3.0f,
            95.0f,
            15.0f,
            0.8f,
            4.0f,
            0.35f,
            1.5f,
            0.24f,
            1.5,
            0.10f,
            13.0f,
            28.0f,
            8.0f,
            44.0f,
            60
    ),
    CONTINUOUS(
            "持续切割",
            "按住右键持续扫射",
            0xFF5500,
            0xFFFFCC,
            0xFF2200,
            0.34f,
            0.34f,
            false,
            3.5f,
            0.5f,
            2.5f,
            0.30f,
            1.0f,
            0.72f,
            2.8f,
            0.16f,
            1.0f,
            0.85f,
            1.6f,
            2.0f,
            0,
            1.8f,
            0.04f,
            2,
            1.35f,
            0.03f,
            6.0f,
            2.5f,
            0.07f,
            14.0f,
            -1,
            72.0,
            5.0f,
            0.28,
            false,
            1,
            6.0f,
            2.0f,
            45.0f,
            5.0f,
            1.4f,
            2.5f,
            0.30f,
            2.5f,
            0.22f,
            0.9,
            0.08f,
            12.0f,
            22.0f,
            7.0f,
            36.0f,
            0
    ),
    WAVE_PULSE(
            "波能脉冲",
            "右键点射",
            0x12CAFF,
            0xF2FFFF,
            0x174AFF,
            0.90f,
            0.28f,
            true,
            18f,
            0.5f,
            6f,
            0.28f,
            1.0f,
            0.78f,
            2.8f,
            0.24f,
            1.0f,
            0.80f,
            2.2f,
            3.0f,
            0,
            1.8f,
            0.04f,
            0,
            1.0f,
            0.025f,
            0f,
            0f,
            0.04f,
            18.0f,
            0,
            112.0,
            12.0f,
            0.55,
            true,
            8,
            30.0f,
            10.0f,
            85.0f,
            20.0f,
            0.9f,
            0.0f,
            0.30f,
            0.0f,
            0.34f,
            42.0,
            0.15f,
            14.0f,
            34.0f,
            9.0f,
            55.0f,
            18
    );

    private static final BeamPreset[] VALUES = values();

    private final String displayName;
    private final String controlHint;
    private final int colorRgb;
    private final int coreColorRgb;
    private final int glowColorRgb;
    private final float width;
    private final float height;
    private final boolean rectangular;
    private final float durationTicks;
    private final float fadeInTicks;
    private final float fadeOutTicks;
    private final float coreRatio;
    private final float coreAlpha;
    private final float beamAlpha;
    private final float glowScale;
    private final float glowAlpha;
    private final float startScale;
    private final float endScale;
    private final float muzzleGlowSize;
    private final float impactGlowSize;
    private final int ringCount;
    private final float ringSize;
    private final float ringWidth;
    private final int helixCount;
    private final float helixRadiusScale;
    private final float helixWidth;
    private final float helixTurns;
    private final float helixSpeed;
    private final float flickerAmp;
    private final float flickerFreq;
    private final int burstDurationTicks;
    private final double range;
    private final float nearRange;
    private final double hitRadius;
    private final boolean piercing;
    private final int maxEntityHits;
    private final float nearDamage;
    private final float farDamage;
    private final float nearPenetrationMm;
    private final float farPenetrationMm;
    private final float rhaToDistanceRatio;
    private final float baseAccuracyMil;
    private final float accuracyDriftTime;
    private final float igniteSeconds;
    private final float ablationRadius;
    private final double ablationEnergy;
    private final float ablationRoughness;
    private final float lightRadius;
    private final float lightIntensity;
    private final float impactPointRadius;
    private final float impactPointIntensity;
    private final int cooldownTicks;

    BeamPreset(
            String displayName,
            String controlHint,
            int colorRgb,
            int coreColorRgb,
            int glowColorRgb,
            float width,
            float height,
            boolean rectangular,
            float durationTicks,
            float fadeInTicks,
            float fadeOutTicks,
            float coreRatio,
            float coreAlpha,
            float beamAlpha,
            float glowScale,
            float glowAlpha,
            float startScale,
            float endScale,
            float muzzleGlowSize,
            float impactGlowSize,
            int ringCount,
            float ringSize,
            float ringWidth,
            int helixCount,
            float helixRadiusScale,
            float helixWidth,
            float helixTurns,
            float helixSpeed,
            float flickerAmp,
            float flickerFreq,
            int burstDurationTicks,
            double range,
            float nearRange,
            double hitRadius,
            boolean piercing,
            int maxEntityHits,
            float nearDamage,
            float farDamage,
            float nearPenetrationMm,
            float farPenetrationMm,
            float rhaToDistanceRatio,
            float baseAccuracyMil,
            float accuracyDriftTime,
            float igniteSeconds,
            float ablationRadius,
            double ablationEnergy,
            float ablationRoughness,
            float lightRadius,
            float lightIntensity,
            float impactPointRadius,
            float impactPointIntensity,
            int cooldownTicks
    ) {
        this.displayName = displayName;
        this.controlHint = controlHint;
        this.colorRgb = colorRgb;
        this.coreColorRgb = coreColorRgb;
        this.glowColorRgb = glowColorRgb;
        this.width = width;
        this.height = height;
        this.rectangular = rectangular;
        this.durationTicks = durationTicks;
        this.fadeInTicks = fadeInTicks;
        this.fadeOutTicks = fadeOutTicks;
        this.coreRatio = coreRatio;
        this.coreAlpha = coreAlpha;
        this.beamAlpha = beamAlpha;
        this.glowScale = glowScale;
        this.glowAlpha = glowAlpha;
        this.startScale = startScale;
        this.endScale = endScale;
        this.muzzleGlowSize = muzzleGlowSize;
        this.impactGlowSize = impactGlowSize;
        this.ringCount = ringCount;
        this.ringSize = ringSize;
        this.ringWidth = ringWidth;
        this.helixCount = helixCount;
        this.helixRadiusScale = helixRadiusScale;
        this.helixWidth = helixWidth;
        this.helixTurns = helixTurns;
        this.helixSpeed = helixSpeed;
        this.flickerAmp = flickerAmp;
        this.flickerFreq = flickerFreq;
        this.burstDurationTicks = burstDurationTicks;
        this.range = range;
        this.nearRange = nearRange;
        this.hitRadius = hitRadius;
        this.piercing = piercing;
        this.maxEntityHits = maxEntityHits;
        this.nearDamage = nearDamage;
        this.farDamage = farDamage;
        this.nearPenetrationMm = nearPenetrationMm;
        this.farPenetrationMm = farPenetrationMm;
        this.rhaToDistanceRatio = rhaToDistanceRatio;
        this.baseAccuracyMil = baseAccuracyMil;
        this.accuracyDriftTime = accuracyDriftTime;
        this.igniteSeconds = igniteSeconds;
        this.ablationRadius = ablationRadius;
        this.ablationEnergy = ablationEnergy;
        this.ablationRoughness = ablationRoughness;
        this.lightRadius = lightRadius;
        this.lightIntensity = lightIntensity;
        this.impactPointRadius = impactPointRadius;
        this.impactPointIntensity = impactPointIntensity;
        this.cooldownTicks = cooldownTicks;
    }

    public String displayName() { return displayName; }
    public String controlHint() { return controlHint; }
    public int colorRgb() { return colorRgb; }
    public int coreColorRgb() { return coreColorRgb; }
    public int glowColorRgb() { return glowColorRgb; }
    public float width() { return width; }
    public float height() { return height; }
    public boolean rectangular() { return rectangular; }
    public float durationTicks() { return durationTicks; }
    public float fadeInTicks() { return fadeInTicks; }
    public float fadeOutTicks() { return fadeOutTicks; }
    public float coreRatio() { return coreRatio; }
    public float coreAlpha() { return coreAlpha; }
    public float beamAlpha() { return beamAlpha; }
    public float glowScale() { return glowScale; }
    public float glowAlpha() { return glowAlpha; }
    public float startScale() { return startScale; }
    public float endScale() { return endScale; }
    public float muzzleGlowSize() { return muzzleGlowSize; }
    public float impactGlowSize() { return impactGlowSize; }
    public int ringCount() { return ringCount; }
    public float ringSize() { return ringSize; }
    public float ringWidth() { return ringWidth; }
    public int helixCount() { return helixCount; }
    public float helixRadiusScale() { return helixRadiusScale; }
    public float helixWidth() { return helixWidth; }
    public float helixTurns() { return helixTurns; }
    public float helixSpeed() { return helixSpeed; }
    public float flickerAmp() { return flickerAmp; }
    public float flickerFreq() { return flickerFreq; }
    public int burstDurationTicks() { return burstDurationTicks; }
    public double range() { return range; }
    public float nearRange() { return nearRange; }
    public double hitRadius() { return hitRadius; }
    public boolean piercing() { return piercing; }
    public int maxEntityHits() { return maxEntityHits; }
    public float nearDamage() { return nearDamage; }
    public float farDamage() { return farDamage; }
    public float nearPenetrationMm() { return nearPenetrationMm; }
    public float farPenetrationMm() { return farPenetrationMm; }
    public float rhaToDistanceRatio() { return rhaToDistanceRatio; }
    public float baseAccuracyMil() { return baseAccuracyMil; }
    public float accuracyDriftTime() { return accuracyDriftTime; }
    public float igniteSeconds() { return igniteSeconds; }
    public float ablationRadius() { return ablationRadius; }
    public double ablationEnergy() { return ablationEnergy; }
    public float ablationRoughness() { return ablationRoughness; }
    public float lightRadius() { return lightRadius; }
    public float lightIntensity() { return lightIntensity; }
    public float impactPointRadius() { return impactPointRadius; }
    public float impactPointIntensity() { return impactPointIntensity; }
    public int cooldownTicks() { return cooldownTicks; }

    public float damage() { return nearDamage; }
    public float penetrationMm() { return nearPenetrationMm; }

    public float damageAt(float effectiveDist) {
        return BeamMath.interpolateRange(effectiveDist, nearRange, (float) range, nearDamage, farDamage);
    }

    public float penetrationAt(float effectiveDist) {
        return BeamMath.interpolateRange(effectiveDist, nearRange, (float) range, nearPenetrationMm, farPenetrationMm);
    }

    public boolean isPulse() {
        return burstDurationTicks == 0;
    }

    public boolean isBurst() {
        return burstDurationTicks > 0;
    }

    public boolean isContinuous() {
        return burstDurationTicks < 0;
    }

    public boolean isSustainedVisual() {
        return isBurst() || isContinuous();
    }

    public boolean isWavePulse() {
        return this == WAVE_PULSE;
    }

    public BeamPreset next() {
        return VALUES[(ordinal() + 1) % VALUES.length];
    }

    public static BeamPreset byOrdinal(int ordinal) {
        if (ordinal < 0 || ordinal >= VALUES.length) {
            return PULSE;
        }
        return VALUES[ordinal];
    }
}
