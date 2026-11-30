package com.sentientsimulations.projectzomboid.survivorskillobelisk;

import static io.pzstorm.storm.logging.StormLogger.LOGGER;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import zombie.characters.IsoPlayer;
import zombie.network.GameServer;

/**
 * Protects a recovery from the client's next modData upload. PZ's {@code ObjectModData} packet and
 * Lifestyles' {@code SavePlayerData} both replace server tables with the client's copy, so an
 * upload sent before the recovery arrived erases it, and the server's next transmit then erases it
 * on the client.
 *
 * <p>For {@link #WINDOW_NANOS} after a recovery the guard restores anything that goes missing on
 * the server and resends it to the client. The window is short because Lifestyles is allowed to
 * reset this data, and a permanent highest-value merge would undo those resets. Perk XP is not
 * covered; it has its own packets and ledger.
 *
 * <p>Main thread only.
 */
final class RecoveryGuard {

    static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(2);
    static final long RESEND_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);
    static final int MAX_RESENDS = 5;
    private static final long CHECK_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static final Map<String, Watch> WATCHES = new HashMap<>();
    private static long lastCheckNanos;

    /** One player's guarded recovery and its resend budget. */
    static final class Watch {

        private final RecoveredProgress progress;
        private final long startNanos;
        private long lastResendNanos;
        private int resends;
        private boolean resendDue;

        Watch(RecoveredProgress progress, long now) {
            this.progress = progress;
            this.startNanos = now;
            this.lastResendNanos = now - RESEND_INTERVAL_NANOS;
        }

        boolean isExpired(long now) {
            return now - startNanos >= WINDOW_NANOS;
        }

        void requestResend() {
            resendDue = true;
        }

        boolean takeResend(long now) {
            if (!resendDue
                    || resends >= MAX_RESENDS
                    || now - lastResendNanos < RESEND_INTERVAL_NANOS) {
                return false;
            }
            resendDue = false;
            resends++;
            lastResendNanos = now;
            return true;
        }
    }

    private RecoveryGuard() {}

    private static String key(long steamId, String username) {
        return steamId + "|" + username;
    }

    static void watch(long steamId, String username, RecoveredProgress progress) {
        if (progress.isEmpty()) {
            WATCHES.remove(key(steamId, username));
            return;
        }
        WATCHES.put(key(steamId, username), new Watch(progress, System.nanoTime()));
    }

    static void forget(long steamId, String username) {
        WATCHES.remove(key(steamId, username));
    }

    /** Called once per server tick. */
    static void tick() {
        if (WATCHES.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastCheckNanos < CHECK_INTERVAL_NANOS) {
            return;
        }
        lastCheckNanos = now;
        Iterator<Watch> it = WATCHES.values().iterator();
        while (it.hasNext()) {
            if (it.next().isExpired(now)) {
                it.remove();
            }
        }
        for (IsoPlayer player : GameServer.Players) {
            check(player, now);
        }
    }

    /** Called after a client sync has written the player's modData. */
    static void check(IsoPlayer player) {
        if (!WATCHES.isEmpty()) {
            check(player, System.nanoTime());
        }
    }

    private static void check(IsoPlayer player, long now) {
        if (player == null || player.isDead()) {
            return;
        }
        Watch watch = WATCHES.get(key(player.getSteamID(), player.getUsername()));
        if (watch == null || watch.isExpired(now)) {
            return;
        }
        try {
            List<String> restored = watch.progress.restoreLost(player.getModData());
            if (!restored.isEmpty()) {
                LOGGER.info(
                        "[SurvivorSkillObelisk] recovered progress of {} was overwritten; restored"
                                + " {}",
                        player.getUsername(),
                        restored);
                watch.requestResend();
            }
            if (watch.takeResend(now)) {
                GameServer.sendServerCommand(
                        player,
                        RecoverSkillsHandler.MODULE,
                        RecoverSkillsHandler.REPLY_COMMAND,
                        watch.progress.buildPayload());
            }
        } catch (Throwable t) {
            LOGGER.warn(
                    "[SurvivorSkillObelisk] recovery guard failed for {}; dropping it",
                    player.getUsername(),
                    t);
            forget(player.getSteamID(), player.getUsername());
        }
    }
}
