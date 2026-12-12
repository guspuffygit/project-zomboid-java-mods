package com.sentientsimulations.projectzomboid.extralogging.animal;

import com.sentientsimulations.projectzomboid.extralogging.VehicleRemovalContext;
import io.pzstorm.storm.transfer.StormTransferHandler;
import zombie.characters.IsoPlayer;
import zombie.core.raknet.UdpConnection;

/**
 * Main-thread state for {@link AnimalAudit}: who is acting, whether routine churn is running, and
 * the pre-removal snapshot of the animal {@code IsoAnimal.delete()} is tearing down. Scopes nest;
 * each enter returns a {@link Frame} holding the previous values, and the matching exit restores
 * them.
 */
public final class AnimalAuditContext {

    /** Who triggered the code running now. {@code admin} marks cheat-capability deletes. */
    public record Actor(String source, String username, String steamId, boolean admin) {

        static Actor ofPlayer(String source, Object player, boolean admin) {
            if (player instanceof IsoPlayer p) {
                return new Actor(source, p.getUsername(), String.valueOf(p.getSteamID()), admin);
            }
            return new Actor(source, null, null, admin);
        }

        static Actor ofConnection(String source, Object connection, boolean admin) {
            if (connection instanceof UdpConnection c) {
                String name = null;
                for (String candidate : c.usernames) {
                    if (candidate != null) {
                        name = candidate;
                        break;
                    }
                }
                return new Actor(source, name, String.valueOf(c.getSteamId()), admin);
            }
            return new Actor(source, null, null, admin);
        }
    }

    /** Values a scope replaced, plus the subject a timed action captured before it ran. */
    public static final class Frame {
        final Actor actor;
        final int removeAllCount;
        String event;
        Object animal;
        String subject;
        String pos;
        String from;

        Frame(Actor actor, int removeAllCount) {
            this.actor = actor;
            this.removeAllCount = removeAllCount;
        }
    }

    static final class State {
        Actor actor;
        int suppress;
        int removeAllCount = -1;
        Object deleting;
        String deletingFrom;
        String deletingPos;
    }

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private AnimalAuditContext() {}

    static State state() {
        return STATE.get();
    }

    static Frame enter(Actor actor) {
        State s = state();
        Frame frame = new Frame(s.actor, s.removeAllCount);
        s.actor = actor;
        return frame;
    }

    static void exit(Frame frame) {
        if (frame == null) {
            return;
        }
        State s = state();
        s.actor = frame.actor;
        s.removeAllCount = frame.removeAllCount;
    }

    /**
     * The scoped actor, else the player whose Storm transfer is running, else the sender of the
     * client command in scope, else null.
     */
    static Actor actor() {
        Actor actor = state().actor;
        if (actor != null) {
            return actor;
        }
        IsoPlayer mover = StormTransferHandler.executingPlayer();
        if (mover != null) {
            return Actor.ofPlayer("StormTransfer", mover, false);
        }
        String command = VehicleRemovalContext.command();
        if (command == null) {
            return null;
        }
        return new Actor(
                "clientCommand:" + command,
                VehicleRemovalContext.username(),
                VehicleRemovalContext.steamId(),
                command.startsWith("animal."));
    }
}
