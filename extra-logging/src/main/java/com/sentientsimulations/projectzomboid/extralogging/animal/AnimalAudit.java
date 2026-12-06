package com.sentientsimulations.projectzomboid.extralogging.animal;

import static com.sentientsimulations.projectzomboid.extralogging.CallStacks.javaStack;
import static com.sentientsimulations.projectzomboid.extralogging.CallStacks.luaStack;
import static io.pzstorm.storm.logging.StormLogger.LOGGER;

import com.sentientsimulations.projectzomboid.extralogging.ExtraLoggerFactory;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAuditContext.Actor;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAuditContext.Frame;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAuditContext.State;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import se.krka.kahlua.vm.KahluaTable;
import zombie.characters.IsoPlayer;
import zombie.characters.animals.IsoAnimal;
import zombie.characters.animals.datas.AnimalData;
import zombie.inventory.InventoryItem;
import zombie.inventory.types.AnimalInventoryItem;
import zombie.iso.IsoGridSquare;
import zombie.iso.IsoMovingObject;
import zombie.iso.IsoObject;
import zombie.iso.objects.IsoDeadBody;
import zombie.network.fields.character.Player;
import zombie.popman.animal.AnimalInstanceManager;
import zombie.vehicles.BaseVehicle;

/**
 * Writes {@code animal-audit.log}: one line per animal pickup, drop, trailer and hutch move, kill,
 * butcher, admin delete, and unexplained removal from {@code AnimalInstanceManager}. Entry points
 * take {@code Object} so the advice classes never name a patched type.
 */
public final class AnimalAudit {

    static final String NONE = "-";

    private static final class Out {
        static final org.slf4j.Logger LOG = ExtraLoggerFactory.createLogger("animal-audit");
    }

    private AnimalAudit() {}

    // Scopes

    public static Object actionEnter(String type, Object action) {
        Object character = action instanceof KahluaTable t ? t.rawget("character") : null;
        Frame frame = AnimalAuditContext.enter(Actor.ofPlayer(type, character, false));
        try {
            captureActionSubject(frame, type, action);
        } catch (Throwable t) {
            LOGGER.error("animal-audit: actionEnter failed", t);
        }
        return frame;
    }

    public static void actionExit(Object frameObj, boolean completed) {
        Frame frame = (Frame) frameObj;
        try {
            if (frame != null && completed && frame.event != null) {
                emit(actionLine(frame, AnimalAuditContext.actor()));
            }
        } catch (Throwable t) {
            LOGGER.error("animal-audit: actionExit failed", t);
        } finally {
            AnimalAuditContext.exit(frame);
        }
    }

    /** A killed animal is re-read here, so the line shows it dead where the kill left it. */
    static String actionLine(Frame frame, Actor actor) {
        IsoAnimal killed = frame.animal instanceof IsoAnimal a ? a : null;
        return line(
                frame.event,
                killed != null ? subject(killed) : frame.subject,
                killed != null ? pos(killed) : frame.pos,
                frame.from,
                "butcher".equals(frame.event) ? "butchered" : "killed",
                actor,
                "");
    }

    public static Object transactionEnter(Object connectionPlayer) {
        Object player = connectionPlayer instanceof Player p ? p.getPlayer() : null;
        return AnimalAuditContext.enter(Actor.ofPlayer("ItemTransaction", player, false));
    }

    /** {@code pending} is one of {@code StormTransferHandler}'s private records. */
    public static Object stormTransferEnter(String source, Object pending) {
        Object player = null;
        try {
            if (pending != null) {
                player = PENDING_PLAYER.get(pending.getClass()).invoke(pending);
            }
        } catch (Throwable t) {
            LOGGER.error("animal-audit: stormTransferEnter failed", t);
        }
        return AnimalAuditContext.enter(Actor.ofPlayer(source, player, false));
    }

    private static final ClassValue<Method> PENDING_PLAYER =
            new ClassValue<>() {
                @Override
                protected Method computeValue(Class<?> type) {
                    try {
                        Method accessor = type.getDeclaredMethod("player");
                        accessor.setAccessible(true);
                        return accessor;
                    } catch (NoSuchMethodException e) {
                        throw new IllegalStateException(type.getName() + " has no player()", e);
                    }
                }
            };

    public static Object adminPacketEnter(Object connection) {
        return AnimalAuditContext.enter(
                Actor.ofConnection("AnimalUpdatePacket.delete", connection, true));
    }

    public static Object removeAllEnter(Object connection) {
        Frame frame =
                AnimalAuditContext.enter(Actor.ofConnection("/remove animals", connection, true));
        AnimalAuditContext.state().removeAllCount = 0;
        return frame;
    }

    public static void removeAllExit(Object frameObj) {
        try {
            State s = AnimalAuditContext.state();
            emit("event=admin-remove-all count=" + s.removeAllCount + " " + actorFields(s.actor));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: removeAllExit failed", t);
        } finally {
            AnimalAuditContext.exit((Frame) frameObj);
        }
    }

    public static void scopeExit(Object frameObj) {
        AnimalAuditContext.exit((Frame) frameObj);
    }

    public static void suppressEnter() {
        AnimalAuditContext.state().suppress++;
    }

    public static void suppressExit() {
        AnimalAuditContext.state().suppress--;
    }

    /** Clears suppression for a nested call whose deletes are never routine. */
    public static int liftSuppression() {
        State s = AnimalAuditContext.state();
        int saved = s.suppress;
        s.suppress = 0;
        return saved;
    }

    public static void restoreSuppression(int saved) {
        AnimalAuditContext.state().suppress = saved;
    }

    // Moves

    public static void onSetAnimal(Object itemObj, Object animalObj) {
        try {
            if (!(animalObj instanceof IsoAnimal animal) || animal.getHutch() != null) {
                return;
            }
            Actor actor = AnimalAuditContext.actor();
            String event;
            if (animal.isExistInTheWorld()) {
                event = "pickup";
            } else if (actor != null && animal.getVehicle() == null) {
                event = "to-item";
            } else {
                return;
            }
            emit(
                    line(
                            event,
                            subject(animal),
                            pos(animal),
                            holder(animal),
                            itemHolder(itemObj),
                            actor,
                            ""));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: onSetAnimal failed", t);
        }
    }

    /** Snapshot taken before {@code AddWorldInventoryItem} turns a held animal into a new one. */
    public static final class Drop {
        final IsoAnimal held;
        final String from;
        final IsoAnimal occupant;
        final String occupantFrom;
        final String occupantPos;

        Drop(IsoAnimal held, String from, IsoAnimal occupant) {
            this.held = held;
            this.from = from;
            this.occupant = occupant;
            this.occupantFrom = occupant != null ? holder(occupant) : null;
            this.occupantPos = occupant != null ? pos(occupant) : null;
        }
    }

    public static Object dropEnter(Object itemObj) {
        try {
            if (!(itemObj instanceof AnimalInventoryItem item) || item.getAnimal() == null) {
                return null;
            }
            IsoAnimal held = item.getAnimal();
            IsoAnimal occupant = AnimalInstanceManager.getInstance().get(held.getOnlineID());
            AnimalAuditContext.state().suppress++;
            return new Drop(held, itemHolder(item), occupant);
        } catch (Throwable t) {
            LOGGER.error("animal-audit: dropEnter failed", t);
            return null;
        }
    }

    public static void dropExit(Object dropObj) {
        if (!(dropObj instanceof Drop drop)) {
            return;
        }
        AnimalAuditContext.state().suppress--;
        try {
            IsoAnimal placed = AnimalInstanceManager.getInstance().get(drop.held.getOnlineID());
            boolean placedNew = placed != null && placed != drop.held && placed != drop.occupant;
            for (String line :
                    dropLines(drop, placedNew ? placed : null, AnimalAuditContext.actor())) {
                emit(line);
            }
        } catch (Throwable t) {
            LOGGER.error("animal-audit: dropExit failed", t);
        }
    }

    /** A null {@code placed} means the square took the item as a corpse instead. */
    static List<String> dropLines(Drop drop, IsoAnimal placed, Actor actor) {
        List<String> lines = new ArrayList<>(2);
        if (placed == null) {
            lines.add(
                    line(
                            "drop",
                            subject(drop.held),
                            pos(drop.held),
                            drop.from,
                            "corpse",
                            actor,
                            ""));
            return lines;
        }
        lines.add(line("drop", subject(placed), pos(placed), drop.from, "world", actor, ""));
        if (drop.occupant != null && drop.occupant != drop.held) {
            lines.add(
                    line(
                            "drop-collision",
                            subject(drop.occupant),
                            drop.occupantPos,
                            drop.occupantFrom,
                            "unregistered",
                            actor,
                            "dropped=[" + subject(drop.held) + "]"));
        }
        return lines;
    }

    public static void trailerIn(Object vehicleObj, Object animalObj, Object player) {
        try {
            if (!(animalObj instanceof IsoAnimal animal)) {
                return;
            }
            Actor actor = AnimalAuditContext.actor();
            if (actor == null && player != null) {
                actor = Actor.ofPlayer("addAnimalFromHandsInTrailer", player, false);
            }
            if (actor == null) {
                return;
            }
            emit(
                    line(
                            "trailer-in",
                            subject(animal),
                            vehicleObj instanceof BaseVehicle v ? pos(v) : pos(animal),
                            player != null ? handsHolder(player, animal) : holder(animal),
                            trailer(vehicleObj),
                            actor,
                            ""));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: trailerIn failed", t);
        }
    }

    public static String trailerOutEnter(Object vehicleObj) {
        return trailer(vehicleObj);
    }

    public static void trailerOutExit(Object animalObj, String from, Object result) {
        try {
            if (!(animalObj instanceof IsoAnimal animal) || result == null) {
                return;
            }
            IsoAnimal out = result instanceof IsoAnimal a ? a : animal;
            emit(
                    line(
                            "trailer-out",
                            subject(out),
                            pos(out),
                            from,
                            result instanceof IsoDeadBody ? "corpse" : "world",
                            AnimalAuditContext.actor(),
                            ""));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: trailerOutExit failed", t);
        }
    }

    /** Behaviour moves animals in and out every night, so only an actor's moves are logged. */
    public static String hutchInEnter(Object animalObj) {
        if (!(animalObj instanceof IsoAnimal animal) || AnimalAuditContext.actor() == null) {
            return null;
        }
        return holder(animal);
    }

    public static void hutchInExit(Object hutchObj, Object animalObj, String from, boolean added) {
        try {
            if (from == null || !added || !(animalObj instanceof IsoAnimal animal)) {
                return;
            }
            emit(
                    line(
                            "hutch-in",
                            subject(animal),
                            pos(animal),
                            from,
                            hutch(hutchObj),
                            AnimalAuditContext.actor(),
                            ""));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: hutchInExit failed", t);
        }
    }

    public static void hutchOut(Object hutchObj, Object animalObj) {
        try {
            if (!(animalObj instanceof IsoAnimal animal)) {
                return;
            }
            Actor actor = AnimalAuditContext.actor();
            boolean grab = actor != null && actor.source().startsWith("ISHutchGrab");
            emit(
                    line(
                            "hutch-out",
                            subject(animal),
                            pos(animal),
                            hutch(hutchObj),
                            grab ? grabbedItem(animal) : "released",
                            actor,
                            ""));
        } catch (Throwable t) {
            LOGGER.error("animal-audit: hutchOut failed", t);
        }
    }

    // Removals

    /** {@code delete()} clears the square before it unregisters, so the holder is read here. */
    public static void beforeDelete(Object animalObj) {
        try {
            if (animalObj instanceof IsoAnimal animal) {
                State s = AnimalAuditContext.state();
                s.deleting = animal;
                s.deletingFrom = holder(animal);
                s.deletingPos = pos(animal);
            }
        } catch (Throwable t) {
            LOGGER.error("animal-audit: beforeDelete failed", t);
        }
    }

    public static void afterDelete() {
        State s = AnimalAuditContext.state();
        s.deleting = null;
        s.deletingFrom = null;
        s.deletingPos = null;
    }

    public static void onUnregister(Object animalObj) {
        try {
            if (!(animalObj instanceof IsoAnimal animal)) {
                return;
            }
            State s = AnimalAuditContext.state();
            boolean snapshot = s.deleting == animal;
            String from = snapshot ? s.deletingFrom : holder(animal);
            String pos = snapshot ? s.deletingPos : pos(animal);
            IsoAnimal occupant = AnimalInstanceManager.getInstance().get(animal.getOnlineID());
            if (s.removeAllCount >= 0) {
                s.removeAllCount++;
            }
            for (String line :
                    unregisterLines(
                            animal,
                            from,
                            pos,
                            AnimalAuditContext.actor(),
                            s.suppress > 0,
                            s.removeAllCount >= 0,
                            occupant)) {
                emit(line);
            }
        } catch (Throwable t) {
            LOGGER.error("animal-audit: onUnregister failed", t);
        }
    }

    static List<String> unregisterLines(
            IsoAnimal animal,
            String from,
            String pos,
            Actor actor,
            boolean suppressed,
            boolean removeAll,
            IsoAnimal occupant) {
        List<String> lines = new ArrayList<>(2);
        if (occupant != null && occupant != animal && !occupant.isDead()) {
            lines.add(
                    line(
                            "unregister-other",
                            subject(occupant),
                            pos(occupant),
                            holder(occupant),
                            "unregistered",
                            actor,
                            "removed=[" + subject(animal) + "] java=" + javaStack()));
        }
        if (removeAll || suppressed) {
            return lines;
        }
        if (actor != null && actor.admin()) {
            lines.add(line("admin-delete", subject(animal), pos, from, "deleted", actor, ""));
        } else if (!animal.isDead() && "world".equals(from)) {
            lines.add(
                    line(
                            "remove",
                            subject(animal),
                            pos,
                            from,
                            "unregistered",
                            actor,
                            "lua=" + luaStack() + " java=" + javaStack()));
        }
        return lines;
    }

    // Formatting

    static String line(
            String event,
            String subject,
            String pos,
            String from,
            String to,
            Actor actor,
            String extra) {
        StringBuilder sb =
                new StringBuilder(192)
                        .append("event=")
                        .append(event)
                        .append(' ')
                        .append(subject)
                        .append(" pos=")
                        .append(pos)
                        .append(" from=")
                        .append(from)
                        .append(" to=")
                        .append(to)
                        .append(' ')
                        .append(actorFields(actor));
        if (!extra.isEmpty()) {
            sb.append(' ').append(extra);
        }
        return sb.toString();
    }

    static String actorFields(Actor actor) {
        if (actor == null) {
            return "player=- steamId=- source=-";
        }
        return "player="
                + orNone(actor.username())
                + " steamId="
                + orNone(actor.steamId())
                + " source="
                + orNone(actor.source());
    }

    static String subject(IsoAnimal animal) {
        return "animalId="
                + animal.getAnimalID()
                + " oid="
                + animal.getOnlineID()
                + " type="
                + orNone(animal.getAnimalType())
                + " breed="
                + breed(animal)
                + " alive="
                + !animal.isDead();
    }

    static String bodySubject(IsoDeadBody body) {
        return "animalId=- oid=- type="
                + orNone(body.getAnimalType())
                + " breed="
                + orNone(body.getBreed())
                + " alive=false";
    }

    static String pos(IsoMovingObject o) {
        return (int) Math.floor(o.getX())
                + ","
                + (int) Math.floor(o.getY())
                + ","
                + (int) Math.floor(o.getZ());
    }

    static String holder(IsoAnimal animal) {
        if (animal.getHutch() != null) {
            return hutch(animal.getHutch());
        }
        if (animal.getVehicle() != null) {
            return trailer(animal.getVehicle());
        }
        if (animal.isExistInTheWorld()) {
            return "world";
        }
        if (animal.getItemID() != 0) {
            return "item(" + animal.getItemID() + ")";
        }
        return "none";
    }

    static String hutch(Object hutchObj) {
        IsoGridSquare sq = hutchObj instanceof IsoObject o ? o.getSquare() : null;
        if (sq == null) {
            return "hutch(?)";
        }
        return "hutch(" + sq.getX() + "," + sq.getY() + "," + sq.getZ() + ")";
    }

    static String trailer(Object vehicleObj) {
        if (!(vehicleObj instanceof BaseVehicle v)) {
            return "trailer(?)";
        }
        return "trailer(id=" + v.getId() + ",sqlId=" + v.sqlId + ")";
    }

    static String itemHolder(Object itemObj) {
        return itemObj instanceof InventoryItem item ? "item(" + item.getID() + ")" : "item(?)";
    }

    /** {@code ISHutchGrabAnimal} binds the new item before it empties the hutch slot. */
    static String grabbedItem(IsoAnimal animal) {
        return animal.getItemID() != 0 ? "item(" + animal.getItemID() + ")" : "item(?)";
    }

    static String handsHolder(Object player, IsoAnimal animal) {
        if (player instanceof IsoPlayer p && p.getInventory() != null) {
            AnimalInventoryItem item = p.getInventory().getAnimalInventoryItem(animal);
            if (item != null) {
                return itemHolder(item);
            }
        }
        return grabbedItem(animal);
    }

    private static void captureActionSubject(Frame frame, String type, Object action) {
        if (!(action instanceof KahluaTable table)) {
            return;
        }
        if ("ISKillAnimalInInventory".equals(type)
                && table.rawget("animalItem") instanceof AnimalInventoryItem item
                && item.getAnimal() != null) {
            IsoAnimal animal = item.getAnimal();
            frame.event = "kill-in-inventory";
            frame.animal = animal;
            frame.subject = subject(animal);
            frame.pos = pos(animal);
            frame.from = itemHolder(item);
        } else if ("ISButcherAnimal".equals(type)
                && table.rawget("body") instanceof IsoDeadBody body
                && body.isAnimal()) {
            frame.event = "butcher";
            frame.subject = bodySubject(body);
            frame.pos =
                    (int) Math.floor(body.getX())
                            + ","
                            + (int) Math.floor(body.getY())
                            + ","
                            + (int) Math.floor(body.getZ());
            frame.from = "corpse(" + body.getObjectIDAsLong() + ")";
        }
    }

    private static String breed(IsoAnimal animal) {
        AnimalData data = animal.getData();
        return data != null && data.getBreed() != null ? orNone(data.getBreed().getName()) : NONE;
    }

    private static String orNone(String value) {
        return value == null || value.isEmpty() ? NONE : value;
    }

    private static void emit(String line) {
        Out.LOG.info(line);
    }
}
