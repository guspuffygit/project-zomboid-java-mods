package com.sentientsimulations.projectzomboid.extralogging;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import se.krka.kahlua.vm.ChunkOrigin;
import se.krka.kahlua.vm.Prototype;

class CallStacksTest {

    private static Prototype prototype(ChunkOrigin origin, String name) {
        Prototype prototype = new Prototype();
        prototype.origin = origin;
        prototype.name = name;
        return prototype;
    }

    @Test
    void frameShowsTheBasenameOfTheSourceFile() {
        ChunkOrigin origin =
                new ChunkOrigin(
                        "ISVehicleMechanics.lua",
                        "/media/lua/client/Vehicles/ISUI/ISVehicleMechanics.lua",
                        null);
        assertEquals(
                "ISVehicleMechanics.lua:onCheat",
                CallStacks.frameLabel(prototype(origin, "onCheat")));
    }

    @Test
    void chunkWithoutASourceFileStillGetsAFrame() {
        assertEquals(
                "null:reload",
                CallStacks.frameLabel(prototype(ChunkOrigin.NONE, "reload")));
    }
}
