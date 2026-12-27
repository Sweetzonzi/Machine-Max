package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import java.util.UUID;

/** 预计工时相等时按座位与乘员身份稳定决胜。已认领的执行者由 LoaderRoster 优先保留。 */
final class ReloadCrewSelection {
    private ReloadCrewSelection() {
    }

    static boolean precedes(int part, String seat, UUID person, int otherPart, String otherSeat, UUID otherPerson) {
        if (part != otherPart) return part < otherPart;
        int order = seat.compareTo(otherSeat);
        return order != 0 ? order < 0 : person.compareTo(otherPerson) < 0;
    }
}
