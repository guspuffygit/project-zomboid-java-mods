package com.sentientsimulations.projectzomboid.extralogging;

import zombie.network.fields.IPositional;

/** Formats a packet's position field, whatever concrete type the game version uses. */
final class Positions {

    private Positions() {}

    static String of(Object positional) {
        if (positional instanceof IPositional p) {
            return "(%s,%s,%s)".formatted(p.getX(), p.getY(), p.getZ());
        }
        return "(?)";
    }
}
