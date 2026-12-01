package io.github.sweetzonzi.machine_max.common.mech.target;

/** A classification from one observer's perspective, not a property of a target. */
public enum TargetRelation {
    FRIENDLY,
    /** Explicitly classified as neutral. */
    NEUTRAL,
    HOSTILE,
    /** Available information does not establish a relation. */
    UNKNOWN
}
