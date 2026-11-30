package com.sentientsimulations.projectzomboid.survivorskillobelisk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import se.krka.kahlua.j2se.KahluaTableImpl;
import se.krka.kahlua.vm.KahluaTable;

class RecoveredProgressTest {

    private static final Supplier<KahluaTable> NEW_TABLE =
            () -> new KahluaTableImpl(new HashMap<>());
    private static final String INVENTIONS =
            "{\"specialMax\":3,\"Robot\":{\"level\":2,\"numCreated\":1}}";

    private KahluaTable modData;
    private RecoveredProgress progress;

    private static KahluaTable table() {
        return NEW_TABLE.get();
    }

    private static KahluaTable hiddenSkill(double level, double xp, double next) {
        KahluaTable entry = table();
        entry.rawset(1, Double.valueOf(level));
        entry.rawset(2, Double.valueOf(xp));
        entry.rawset(3, Double.valueOf(next));
        return entry;
    }

    private static KahluaTable ambition(double progress, boolean active) {
        KahluaTable entry = table();
        entry.rawset("name", "LSTrailblazer");
        entry.rawset("cat", "explore");
        entry.rawset("texture", "trail");
        entry.rawset("disable", Boolean.FALSE);
        entry.rawset("completed", Boolean.FALSE);
        entry.rawset("isActive", active);
        entry.rawset("isPassive", Boolean.FALSE);
        entry.rawset("goal1", 60000.0);
        entry.rawset("goal1progress", progress);
        entry.rawset("goal2progress", Boolean.TRUE);
        return entry;
    }

    private static KahluaTable recoveredModData() {
        KahluaTable data = table();
        KahluaTable skills = table();
        skills.rawset("Yoga", hiddenSkill(10, 500, 9000));
        data.rawset("LSHiddenSkills", skills);
        KahluaTable ambitions = table();
        ambitions.rawset("LSTrailblazer", ambition(54031, true));
        data.rawset("Ambitions", ambitions);
        KahluaTable song = table();
        song.rawset("name", "Ode");
        song.rawset("level", 4.0);
        song.rawset("length", 60.0);
        KahluaTable songs = table();
        songs.rawset(1, song);
        data.rawset("PianoLearnedTracks", songs);
        data.rawset("invData", LuaTableJson.decode(INVENTIONS, NEW_TABLE));
        return data;
    }

    private static RecoveredProgress capture(KahluaTable data) {
        return RecoveredProgress.capture(
                data,
                List.of(
                        new SurvivorSkillObeliskRepository.LearnedSongRow(
                                "Piano", "Ode", null, 4.0, 60.0, 0.0)),
                List.of(
                        new SurvivorSkillObeliskRepository.AmbitionRow(
                                "LSTrailblazer",
                                "explore",
                                "trail",
                                false,
                                true,
                                false,
                                new String[6],
                                new String[6])),
                List.of(new SurvivorSkillObeliskRepository.HiddenSkillRow("Yoga", 10, 500, 9000)),
                INVENTIONS,
                NEW_TABLE);
    }

    @BeforeEach
    void setUp() {
        modData = recoveredModData();
        progress = capture(modData);
    }

    private KahluaTable child(String key, String name) {
        return (KahluaTable) ((KahluaTable) modData.rawget(key)).rawget(name);
    }

    @Test
    void intactProgressIsLeftAlone() {
        assertEquals(List.of(), progress.restoreLost(modData));
    }

    @Test
    void wipedTableIsFullyRestored() {
        modData = table();

        assertEquals(
                List.of(
                        "song Piano/Ode",
                        "ambition LSTrailblazer",
                        "hidden skill Yoga",
                        "inventions"),
                progress.restoreLost(modData));

        assertEquals(10.0, child("LSHiddenSkills", "Yoga").rawget(1));
        assertEquals(9000.0, child("LSHiddenSkills", "Yoga").rawget(3));
        KahluaTable trail = child("Ambitions", "LSTrailblazer");
        assertEquals(54031.0, trail.rawget("goal1progress"));
        assertEquals("trail", trail.rawget("texture"));
        assertEquals(true, trail.rawget("isActive"));
        assertEquals(1, ((KahluaTable) modData.rawget("PianoLearnedTracks")).len());
        assertEquals(3.0, ((KahluaTable) modData.rawget("invData")).rawget("specialMax"));
        assertEquals(List.of(), progress.restoreLost(modData));
    }

    @Test
    void staleHiddenSkillSyncCannotErase() {
        KahluaTable sent = table();
        sent.rawset("Yoga", hiddenSkill(0, 0, 100));
        SyncHiddenSkillsHandler.mirrorHiddenSkills(sent, modData, NEW_TABLE);

        assertEquals(List.of("hidden skill Yoga"), progress.restoreLost(modData));
        assertEquals(10.0, child("LSHiddenSkills", "Yoga").rawget(1));
        assertEquals(500.0, child("LSHiddenSkills", "Yoga").rawget(2));
    }

    @Test
    void staleAmbitionSyncCannotErase() {
        KahluaTable stale = ambition(12, false);
        stale.rawset("goal2progress", Boolean.FALSE);
        KahluaTable sent = table();
        sent.rawset("LSTrailblazer", stale);
        SyncAmbitionsHandler.mergeAmbitions(sent, modData, NEW_TABLE);

        assertEquals(List.of("ambition LSTrailblazer"), progress.restoreLost(modData));
        KahluaTable trail = child("Ambitions", "LSTrailblazer");
        assertEquals(54031.0, trail.rawget("goal1progress"));
        assertEquals(true, trail.rawget("goal2progress"));
        assertEquals(true, trail.rawget("isActive"));
    }

    @Test
    void newerProgressIsKept() {
        child("Ambitions", "LSTrailblazer").rawset("goal1progress", 54100.0);
        child("Ambitions", "LSTrailblazer").rawset("goal2progress", Boolean.FALSE);
        child("Ambitions", "LSTrailblazer").rawset("ogKills", 7.0);
        child("LSHiddenSkills", "Yoga").rawset(2, Double.valueOf(900.0));

        assertEquals(List.of("ambition LSTrailblazer"), progress.restoreLost(modData));

        KahluaTable trail = child("Ambitions", "LSTrailblazer");
        assertEquals(54100.0, trail.rawget("goal1progress"));
        assertEquals(true, trail.rawget("goal2progress"));
        assertEquals(7.0, trail.rawget("ogKills"));
        assertEquals(900.0, child("LSHiddenSkills", "Yoga").rawget(2));
    }

    @Test
    void ambitionTheAdminDisabledStaysDisabled() {
        ((KahluaTable) modData.rawget("Ambitions")).rawset("LSTrailblazer", Boolean.FALSE);

        assertEquals(List.of(), progress.restoreLost(modData));
        assertEquals(false, ((KahluaTable) modData.rawget("Ambitions")).rawget("LSTrailblazer"));
    }

    @Test
    void ambitionThePlayerDroppedIsNotReactivated() {
        child("Ambitions", "LSTrailblazer").rawset("isActive", Boolean.FALSE);
        assertEquals(List.of(), progress.restoreLost(modData));

        child("Ambitions", "LSTrailblazer").rawset("goal1progress", 0.0);
        progress.restoreLost(modData);

        assertEquals(54031.0, child("Ambitions", "LSTrailblazer").rawget("goal1progress"));
        assertEquals(false, child("Ambitions", "LSTrailblazer").rawget("isActive"));
    }

    @Test
    void payloadCarriesTheRecoveredValues() {
        KahluaTable payload = progress.buildPayload();

        assertEquals(true, payload.rawget("reapply"));
        KahluaTable yoga = (KahluaTable) ((KahluaTable) payload.rawget("hiddenSkills")).rawget(1);
        assertEquals("Yoga", yoga.rawget("skill"));
        assertEquals(10.0, yoga.rawget("level"));
        KahluaTable trail = (KahluaTable) ((KahluaTable) payload.rawget("ambitions")).rawget(1);
        assertEquals(54031.0, trail.rawget("goal1progress"));
        KahluaTable song = (KahluaTable) ((KahluaTable) payload.rawget("learnedSongs")).rawget(1);
        assertEquals("Piano", song.rawget("instrument"));
        assertEquals("Ode", song.rawget("name"));
        assertEquals(3.0, ((KahluaTable) payload.rawget("inventions")).rawget("specialMax"));
    }

    @Test
    void capturesNothingWhenLifestylesDataIsAbsent() {
        assertTrue(RecoveredProgress.capture(table(), null, null, null, null, NEW_TABLE).isEmpty());
        assertFalse(progress.isEmpty());
    }

    @Test
    void resendsAreSpacedAndCapped() {
        RecoveryGuard.Watch watch = new RecoveryGuard.Watch(progress, 0);
        assertFalse(watch.takeResend(0));

        watch.requestResend();
        assertTrue(watch.takeResend(0));
        watch.requestResend();
        assertFalse(watch.takeResend(RecoveryGuard.RESEND_INTERVAL_NANOS - 1));

        int sent = 1;
        for (long i = 1; i <= 20; i++) {
            watch.requestResend();
            if (watch.takeResend(i * RecoveryGuard.RESEND_INTERVAL_NANOS)) {
                sent++;
            }
        }
        assertEquals(RecoveryGuard.MAX_RESENDS, sent);
    }

    @Test
    void watchExpires() {
        RecoveryGuard.Watch watch = new RecoveryGuard.Watch(progress, 10);
        assertFalse(watch.isExpired(10 + RecoveryGuard.WINDOW_NANOS - 1));
        assertTrue(watch.isExpired(10 + RecoveryGuard.WINDOW_NANOS));
    }
}
