package com.sentientsimulations.projectzomboid.guspuffyatfpatches;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import se.krka.kahlua.vm.KahluaTable;
import se.krka.kahlua.vm.KahluaTableIterator;
import zombie.characters.IsoPlayer;
import zombie.core.raknet.UdpConnection;
import zombie.iso.IsoObject;

/** Holds the server's {@code DO93_} modData keys across a client's modData upload. */
public final class DrugStateUploadGuard {

    private static final String KEY_PREFIX = "DO93_";

    private DrugStateUploadGuard() {}

    public static Map<IsoPlayer, Map<String, Object>> capture(Object connection) {
        Map<IsoPlayer, Map<String, Object>> captured = new HashMap<>();
        if (connection instanceof UdpConnection udpConnection) {
            for (IsoPlayer player : udpConnection.players) {
                if (player != null) {
                    captured.put(player, capture(player.getModData()));
                }
            }
        }
        return captured;
    }

    public static void restore(Map<IsoPlayer, Map<String, Object>> captured, IsoObject target) {
        if (captured == null || !(target instanceof IsoPlayer)) {
            return;
        }
        Map<String, Object> entries = captured.get(target);
        if (entries != null) {
            restore(entries, target.getModData());
        }
    }

    static Map<String, Object> capture(KahluaTable modData) {
        Map<String, Object> entries = new HashMap<>();
        KahluaTableIterator iterator = modData.iterator();
        while (iterator.advance()) {
            if (isGuarded(iterator.getKey())) {
                entries.put((String) iterator.getKey(), iterator.getValue());
            }
        }
        return entries;
    }

    static void restore(Map<String, Object> entries, KahluaTable modData) {
        List<Object> uploaded = new ArrayList<>();
        KahluaTableIterator iterator = modData.iterator();
        while (iterator.advance()) {
            if (isGuarded(iterator.getKey())) {
                uploaded.add(iterator.getKey());
            }
        }
        for (Object key : uploaded) {
            modData.rawset(key, null);
        }
        entries.forEach(modData::rawset);
    }

    private static boolean isGuarded(Object key) {
        return key instanceof String name && name.startsWith(KEY_PREFIX);
    }
}
