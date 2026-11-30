package com.sentientsimulations.projectzomboid.survivorskillobelisk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import se.krka.kahlua.vm.KahluaTable;

/**
 * A copy of the Lifestyles progress one recovery wrote into a character's modData. {@link
 * #restoreLost} puts back whatever has gone missing from the live table since, and never lowers
 * progress the character has made on top of it.
 */
final class RecoveredProgress {

    private static final String AMBITIONS_KEY = "Ambitions";
    private static final String HIDDEN_SKILLS_KEY = "LSHiddenSkills";
    private static final String TRACKS_SUFFIX = "LearnedTracks";
    private static final List<String> ACTIVITY_FLAGS = List.of("isActive", "isPassive");

    private record Song(String instrument, String name, KahluaTable entry) {}

    private record HiddenSkill(double level, double xp, double xpForNextLevel) {}

    private final Supplier<KahluaTable> newTable;
    private final List<Song> songs = new ArrayList<>();
    private final Map<String, KahluaTable> ambitions = new LinkedHashMap<>();
    private final Map<String, HiddenSkill> hiddenSkills = new LinkedHashMap<>();
    private KahluaTable inventions;

    private RecoveredProgress(Supplier<KahluaTable> newTable) {
        this.newTable = newTable;
    }

    /**
     * Copy the recovered rows' entries out of {@code modData}, which must already hold the result
     * of the recovery. Null lists are slices the server does not recover.
     */
    static RecoveredProgress capture(
            KahluaTable modData,
            List<SurvivorSkillObeliskRepository.LearnedSongRow> songRows,
            List<SurvivorSkillObeliskRepository.AmbitionRow> ambitionRows,
            List<SurvivorSkillObeliskRepository.HiddenSkillRow> hiddenSkillRows,
            String inventionsJson,
            Supplier<KahluaTable> newTable) {
        RecoveredProgress progress = new RecoveredProgress(newTable);
        if (songRows != null) {
            for (SurvivorSkillObeliskRepository.LearnedSongRow row : songRows) {
                progress.captureSong(modData, row);
            }
        }
        if (ambitionRows != null && modData.rawget(AMBITIONS_KEY) instanceof KahluaTable live) {
            for (SurvivorSkillObeliskRepository.AmbitionRow row : ambitionRows) {
                progress.captureAmbition(live, row);
            }
        }
        if (hiddenSkillRows != null
                && modData.rawget(HIDDEN_SKILLS_KEY) instanceof KahluaTable live) {
            for (SurvivorSkillObeliskRepository.HiddenSkillRow row : hiddenSkillRows) {
                progress.captureHiddenSkill(live, row);
            }
        }
        if (inventionsJson != null) {
            progress.inventions = LuaTableJson.decode(inventionsJson, newTable);
        }
        return progress;
    }

    private void captureSong(
            KahluaTable modData, SurvivorSkillObeliskRepository.LearnedSongRow row) {
        if (row.instrument() == null
                || row.songName() == null
                || !(modData.rawget(row.instrument() + TRACKS_SUFFIX)
                        instanceof KahluaTable list)) {
            return;
        }
        KahluaTable live = findSong(list, row.songName());
        if (live != null) {
            songs.add(new Song(row.instrument(), row.songName(), copySong(live)));
        }
    }

    private void captureAmbition(KahluaTable live, SurvivorSkillObeliskRepository.AmbitionRow row) {
        if (row.name() != null && live.rawget(row.name()) instanceof KahluaTable entry) {
            ambitions.put(row.name(), copyAmbition(entry));
        }
    }

    private void captureHiddenSkill(
            KahluaTable live, SurvivorSkillObeliskRepository.HiddenSkillRow row) {
        if (row.skill() != null
                && live.rawget(row.skill()) instanceof KahluaTable entry
                && entry.rawget(1) instanceof Double level
                && entry.rawget(2) instanceof Double xp
                && entry.rawget(3) instanceof Double xpForNextLevel) {
            hiddenSkills.put(row.skill(), new HiddenSkill(level, xp, xpForNextLevel));
        }
    }

    boolean isEmpty() {
        return songs.isEmpty()
                && ambitions.isEmpty()
                && hiddenSkills.isEmpty()
                && (inventions == null || inventions.isEmpty());
    }

    /** Put back recovered progress missing from {@code modData}; returns what was missing. */
    List<String> restoreLost(KahluaTable modData) {
        List<String> restored = new ArrayList<>();
        restoreSongs(modData, restored);
        restoreAmbitions(modData, restored);
        restoreHiddenSkills(modData, restored);
        if (inventions != null && restoreInventions(modData)) {
            restored.add("inventions");
        }
        return restored;
    }

    private void restoreSongs(KahluaTable modData, List<String> restored) {
        for (Song song : songs) {
            KahluaTable list = childTable(modData, song.instrument() + TRACKS_SUFFIX);
            if (findSong(list, song.name()) == null) {
                list.rawset(list.len() + 1, copySong(song.entry()));
                restored.add("song " + song.instrument() + "/" + song.name());
            }
        }
    }

    private void restoreAmbitions(KahluaTable modData, List<String> restored) {
        if (ambitions.isEmpty()) {
            return;
        }
        KahluaTable live = childTable(modData, AMBITIONS_KEY);
        for (Map.Entry<String, KahluaTable> target : ambitions.entrySet()) {
            Object current = live.rawget(target.getKey());

            // Lifestyles stores false for an ambition the server admin disabled.
            if (Boolean.FALSE.equals(current)) {
                continue;
            }
            if (!(current instanceof KahluaTable entry)) {
                live.rawset(target.getKey(), copyAmbition(target.getValue()));
                restored.add("ambition " + target.getKey());
            } else if (hasLostProgress(target.getValue(), entry)) {
                mergeAmbition(target.getValue(), entry);
                restored.add("ambition " + target.getKey());
            } else {
                followActivity(target.getValue(), entry);
            }
        }
    }

    private void restoreHiddenSkills(KahluaTable modData, List<String> restored) {
        if (hiddenSkills.isEmpty()) {
            return;
        }
        KahluaTable live = childTable(modData, HIDDEN_SKILLS_KEY);
        for (Map.Entry<String, HiddenSkill> target : hiddenSkills.entrySet()) {
            HiddenSkill saved = target.getValue();
            KahluaTable entry = childTable(live, target.getKey());
            double level = number(entry.rawget(1));
            double xp = number(entry.rawget(2));
            if (level > saved.level() || (level == saved.level() && xp >= saved.xp())) {
                continue;
            }
            entry.rawset(1, Double.valueOf(saved.level()));
            entry.rawset(2, Double.valueOf(saved.xp()));
            entry.rawset(3, Double.valueOf(saved.xpForNextLevel()));
            restored.add("hidden skill " + target.getKey());
        }
    }

    private boolean restoreInventions(KahluaTable modData) {
        return InventionsData.merge(
                inventions, childTable(modData, InventionsData.MOD_DATA_KEY), newTable);
    }

    private static boolean hasLostProgress(KahluaTable target, KahluaTable live) {
        if (isTrue(target.rawget("completed")) && !isTrue(live.rawget("completed"))) {
            return true;
        }
        for (int goal = 1; goal <= 6; goal++) {
            String key = "goal" + goal + "progress";
            if (isBehind(target.rawget(key), live.rawget(key))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBehind(Object target, Object live) {
        if (target instanceof Double saved) {
            return number(live) < saved;
        }
        if (target instanceof Boolean saved) {
            return saved && !isTrue(live);
        }
        return target instanceof String && !(live instanceof String);
    }

    private static void mergeAmbition(KahluaTable target, KahluaTable live) {
        for (String field : SyncAmbitionsHandler.ALLOWED_FIELDS) {
            Object saved = target.rawget(field);
            Object current = live.rawget(field);
            if (saved == null) {
                continue;
            }
            if (field.endsWith("progress")) {
                if (isBehind(saved, current)) {
                    live.rawset(field, saved);
                }
            } else if (field.equals("completed") || ACTIVITY_FLAGS.contains(field)) {
                live.rawset(field, isTrue(saved) || isTrue(current));
            } else {
                live.rawset(field, saved);
            }
        }
    }

    /** Keep an ambition the player has since dropped from being switched back on. */
    private static void followActivity(KahluaTable target, KahluaTable live) {
        for (String flag : ACTIVITY_FLAGS) {
            target.rawset(flag, isTrue(live.rawget(flag)));
        }
    }

    /** The {@code recoveredData} arguments that bring the client back in line. */
    KahluaTable buildPayload() {
        KahluaTable payload = newTable.get();
        payload.rawset("reapply", Boolean.TRUE);
        payload.rawset("learnedSongs", songPayload());
        payload.rawset("ambitions", ambitionPayload());
        payload.rawset("hiddenSkills", hiddenSkillPayload());
        if (inventions != null) {
            KahluaTable copy = InventionsData.copy(inventions, newTable, true);
            if (copy != null) {
                payload.rawset("inventions", copy);
            }
        }
        return payload;
    }

    private KahluaTable songPayload() {
        KahluaTable out = newTable.get();
        int i = 1;
        for (Song song : songs) {
            KahluaTable entry = copySong(song.entry());
            entry.rawset("instrument", song.instrument());
            out.rawset(i++, entry);
        }
        return out;
    }

    private KahluaTable ambitionPayload() {
        KahluaTable out = newTable.get();
        int i = 1;
        for (Map.Entry<String, KahluaTable> ambition : ambitions.entrySet()) {
            KahluaTable entry = copyAmbition(ambition.getValue());
            entry.rawset("name", ambition.getKey());
            out.rawset(i++, entry);
        }
        return out;
    }

    private KahluaTable hiddenSkillPayload() {
        KahluaTable out = newTable.get();
        int i = 1;
        for (Map.Entry<String, HiddenSkill> skill : hiddenSkills.entrySet()) {
            KahluaTable entry = newTable.get();
            entry.rawset("skill", skill.getKey());
            entry.rawset("level", Double.valueOf(skill.getValue().level()));
            entry.rawset("xp", Double.valueOf(skill.getValue().xp()));
            entry.rawset("xpForNextLevel", Double.valueOf(skill.getValue().xpForNextLevel()));
            out.rawset(i++, entry);
        }
        return out;
    }

    private KahluaTable childTable(KahluaTable parent, String key) {
        if (parent.rawget(key) instanceof KahluaTable existing) {
            return existing;
        }
        KahluaTable created = newTable.get();
        parent.rawset(key, created);
        return created;
    }

    private static KahluaTable findSong(KahluaTable list, String name) {
        int length = list.len();
        for (int i = 1; i <= length; i++) {
            if (list.rawget(i) instanceof KahluaTable entry && name.equals(entry.rawget("name"))) {
                return entry;
            }
        }
        return null;
    }

    private KahluaTable copySong(KahluaTable source) {
        return copyFields(source, List.of("name", "sound", "level", "length", "isaddon"));
    }

    private KahluaTable copyAmbition(KahluaTable source) {
        return copyFields(source, SyncAmbitionsHandler.ALLOWED_FIELDS);
    }

    private KahluaTable copyFields(KahluaTable source, List<String> fields) {
        KahluaTable copy = newTable.get();
        for (String field : fields) {
            Object value = source.rawget(field);
            if (value instanceof String || value instanceof Double || value instanceof Boolean) {
                copy.rawset(field, value);
            }
        }
        return copy;
    }

    private static double number(Object value) {
        return value instanceof Double d ? d : 0.0;
    }

    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value);
    }
}
