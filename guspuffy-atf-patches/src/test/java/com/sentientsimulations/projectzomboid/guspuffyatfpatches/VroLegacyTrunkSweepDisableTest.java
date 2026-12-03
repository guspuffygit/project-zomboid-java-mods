package com.sentientsimulations.projectzomboid.guspuffyatfpatches;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import se.krka.kahlua.vm.ChunkOrigin;
import se.krka.kahlua.vm.LuaClosure;
import se.krka.kahlua.vm.Prototype;

class VroLegacyTrunkSweepDisableTest {

    private static LuaClosure closure(String file, String name) {
        Prototype prototype = new Prototype();
        prototype.origin =
                new ChunkOrigin(
                        file, "/mods/VRO/media/lua/server/" + file, "VehicleRepairOverhaul");
        prototype.name = name;
        return new LuaClosure(prototype, null);
    }

    @Test
    void matchesTheSweepByFileAndFunctionName() {
        assertTrue(
                VroLegacyTrunkSweepDisable.isLegacySweep(
                        closure("VRO_TrunkCapacity.lua", "onEveryOneMinute")));
    }

    @Test
    void leavesOtherCallbacksAlone() {
        assertFalse(
                VroLegacyTrunkSweepDisable.isLegacySweep(
                        closure("VRO_TrunkCapacity.lua", "drainQueue")));
        assertFalse(
                VroLegacyTrunkSweepDisable.isLegacySweep(
                        closure("OtherMod.lua", "onEveryOneMinute")));
        Prototype reloaded = new Prototype();
        reloaded.name = "onEveryOneMinute";
        assertFalse(VroLegacyTrunkSweepDisable.isLegacySweep(new LuaClosure(reloaded, null)));
        assertFalse(VroLegacyTrunkSweepDisable.isLegacySweep(null));
    }
}
