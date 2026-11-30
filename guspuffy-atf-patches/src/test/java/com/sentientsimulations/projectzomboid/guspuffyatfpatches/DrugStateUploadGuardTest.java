package com.sentientsimulations.projectzomboid.guspuffyatfpatches;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import se.krka.kahlua.j2se.KahluaTableImpl;
import se.krka.kahlua.vm.KahluaTable;

class DrugStateUploadGuardTest {

    @Test
    void keepsServerDrugKeysAndTakesEverythingElseFromTheUpload() {
        KahluaTable modData = new KahluaTableImpl(new HashMap<>());
        KahluaTable drugState = new KahluaTableImpl(new HashMap<>());
        modData.rawset("DO93_DrugState", drugState);
        modData.rawset("DO93_ToxicityLastUpdate", 200.0);
        modData.rawset("LSAmbitions", "server");
        Map<String, Object> captured = DrugStateUploadGuard.capture(modData);

        modData.wipe();
        modData.rawset("DO93_DrugState", new KahluaTableImpl(new HashMap<>()));
        modData.rawset("DO93_ToxicityLastUpdate", 100.0);
        modData.rawset("DO93_OverdoseLastDeathCheck", 50.0);
        modData.rawset("LSAmbitions", "client");
        modData.rawset(1.0, "number key");
        DrugStateUploadGuard.restore(captured, modData);

        assertSame(drugState, modData.rawget("DO93_DrugState"));
        assertEquals(200.0, modData.rawget("DO93_ToxicityLastUpdate"));
        assertNull(modData.rawget("DO93_OverdoseLastDeathCheck"));
        assertEquals("client", modData.rawget("LSAmbitions"));
        assertEquals("number key", modData.rawget(1.0));
    }

    @Test
    void ignoresAnUploadFromSomethingOtherThanAPlayerConnection() {
        assertEquals(0, DrugStateUploadGuard.capture((Object) "connection").size());
    }
}
