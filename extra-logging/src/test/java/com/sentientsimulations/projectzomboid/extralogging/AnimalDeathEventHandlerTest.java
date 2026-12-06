package com.sentientsimulations.projectzomboid.extralogging;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.pzstorm.storm.animal.AnimalDeathCause;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AnimalDeathEventHandlerTest {

    @Test
    void keepsTheLogsCauseStrings() {
        assertEquals("Dehydration", AnimalDeathEventHandler.causeName(AnimalDeathCause.THIRST));
        assertEquals(
                "HutchNeglect", AnimalDeathEventHandler.causeName(AnimalDeathCause.DIRTY_COOP));
        assertEquals(
                "MilkOverfill", AnimalDeathEventHandler.causeName(AnimalDeathCause.NOT_MILKED));
        assertEquals(
                "MetaPredator", AnimalDeathEventHandler.causeName(AnimalDeathCause.META_PREDATOR));
        assertEquals(
                "VehicleCrash", AnimalDeathEventHandler.causeName(AnimalDeathCause.VEHICLE_CRASH));
    }

    @Test
    void everyCauseHasItsOwnName() {
        Set<String> names = new HashSet<>();
        for (AnimalDeathCause cause : AnimalDeathCause.values()) {
            names.add(AnimalDeathEventHandler.causeName(cause));
        }
        assertEquals(AnimalDeathCause.values().length, names.size());
    }
}
