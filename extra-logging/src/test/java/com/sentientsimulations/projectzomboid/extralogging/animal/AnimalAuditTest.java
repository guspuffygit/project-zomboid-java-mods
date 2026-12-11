package com.sentientsimulations.projectzomboid.extralogging.animal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAuditContext.Actor;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAuditContext.Frame;
import io.pzstorm.storm.transfer.StormTransferHandler;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;
import zombie.characters.IsoPlayer;
import zombie.characters.animals.IsoAnimal;
import zombie.characters.animals.datas.AnimalBreed;
import zombie.characters.animals.datas.AnimalData;
import zombie.iso.IsoGridSquare;
import zombie.iso.IsoMovingObject;
import zombie.iso.objects.IsoHutch;
import zombie.vehicles.BaseVehicle;

/**
 * Line format and logging decisions of {@link AnimalAudit}, on {@code Unsafe}-built game objects.
 */
class AnimalAuditTest {

    private static final Actor PLAYER = new Actor("ISPickupAnimal", "Bob", "7656", false);
    private static final Actor ADMIN = new Actor("AnimalUpdatePacket.delete", "Ada", "7657", true);

    @AfterEach
    void resetState() {
        AnimalAuditContext.State s = AnimalAuditContext.state();
        s.actor = null;
        s.suppress = 0;
        s.removeAllCount = -1;
    }

    @Test
    void lineCarriesEveryField() throws Exception {
        IsoAnimal hen = animal(41, 7, "hen", "rhodeisland", true);
        setPos(hen, 100.7F, 200.2F, 0F);
        assertEquals(
                "event=pickup animalId=41 oid=7 type=hen breed=rhodeisland alive=true"
                        + " pos=100,200,0 from=world to=item(9) player=Bob steamId=7656"
                        + " source=ISPickupAnimal",
                AnimalAudit.line(
                        "pickup",
                        AnimalAudit.subject(hen),
                        AnimalAudit.pos(hen),
                        "world",
                        "item(9)",
                        PLAYER,
                        ""));
    }

    @Test
    void missingActorAndDataPrintDashes() throws Exception {
        IsoAnimal dead = animal(3, 4, null, null, false);
        assertEquals("animalId=3 oid=4 type=- breed=- alive=false", AnimalAudit.subject(dead));
        assertEquals("player=- steamId=- source=-", AnimalAudit.actorFields(null));
    }

    @Test
    void holderPrefersHutchThenTrailerThenWorldThenItem() throws Exception {
        IsoAnimal a = animal(1, 1, "cow", null, true);
        assertEquals("none", AnimalAudit.holder(a));

        set(a, "itemId", 55);
        assertEquals("item(55)", AnimalAudit.holder(a));

        IsoGridSquare sq = square(10, 20, 0);
        a.square = sq;
        sq.getMovingObjects().add(a);
        assertEquals("world", AnimalAudit.holder(a));

        BaseVehicle trailer = allocate(BaseVehicle.class);
        trailer.vehicleId = 12;
        trailer.sqlId = 3400;
        set(a, "vehicle", trailer);
        assertEquals("trailer(id=12,sqlId=3400)", AnimalAudit.holder(a));

        IsoHutch hutch = allocate(IsoHutch.class);
        hutch.square = square(11, 21, 0);
        a.hutch = hutch;
        assertEquals("hutch(11,21,0)", AnimalAudit.holder(a));
    }

    @Test
    void ordinaryDropLogsOneLine() throws Exception {
        IsoAnimal held = animal(5, 9, "hen", null, true);
        IsoAnimal placed = animal(5, 9, "hen", null, true);
        AnimalAudit.Drop drop = new AnimalAudit.Drop(held, "item(77)", held);
        List<String> lines = AnimalAudit.dropLines(drop, placed, PLAYER);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).startsWith("event=drop animalId=5 oid=9"), lines.get(0));
        assertTrue(lines.get(0).contains(" from=item(77) to=world "), lines.get(0));
    }

    @Test
    void deadAnimalDropBecomesACorpse() throws Exception {
        IsoAnimal held = animal(5, 9, "hen", null, false);
        List<String> lines =
                AnimalAudit.dropLines(new AnimalAudit.Drop(held, "item(77)", held), null, PLAYER);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains(" from=item(77) to=corpse "), lines.get(0));
    }

    @Test
    void dropOntoAnotherAnimalsIdLogsTheVictim() throws Exception {
        IsoAnimal held = animal(5, 9, "hen", null, true);
        IsoAnimal victim = animal(88, 9, "cow", null, true);
        IsoGridSquare sq = square(30, 40, 0);
        victim.square = sq;
        sq.getMovingObjects().add(victim);
        AnimalAudit.Drop drop = new AnimalAudit.Drop(held, "item(77)", victim);
        List<String> lines = AnimalAudit.dropLines(drop, held, PLAYER);
        assertEquals(2, lines.size());
        String collision = lines.get(1);
        assertTrue(collision.startsWith("event=drop-collision animalId=88 oid=9 type=cow"));
        assertTrue(collision.contains(" from=world to=unregistered "), collision);
        assertTrue(collision.endsWith(" dropped=[animalId=5 oid=9 type=hen breed=- alive=true]"));
    }

    @Test
    void aliveWorldAnimalRemovedWithoutCauseIsLogged() throws Exception {
        IsoAnimal a = animal(2, 3, "pig", null, true);
        List<String> lines =
                AnimalAudit.unregisterLines(a, "world", "1,2,0", null, false, false, a);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).startsWith("event=remove animalId=2"), lines.get(0));
        assertTrue(lines.get(0).contains(" lua=[] java=["), lines.get(0));
    }

    @Test
    void routineRemovalsStayQuiet() throws Exception {
        IsoAnimal alive = animal(2, 3, "pig", null, true);
        IsoAnimal dead = animal(2, 3, "pig", null, false);
        assertTrue(
                AnimalAudit.unregisterLines(dead, "world", "", null, false, false, dead).isEmpty());
        assertTrue(
                AnimalAudit.unregisterLines(alive, "world", "", null, true, false, alive)
                        .isEmpty());
        assertTrue(
                AnimalAudit.unregisterLines(alive, "world", "", ADMIN, false, true, alive)
                        .isEmpty());
        assertTrue(
                AnimalAudit.unregisterLines(alive, "item(4)", "", null, false, false, alive)
                        .isEmpty());
        assertTrue(
                AnimalAudit.unregisterLines(
                                alive, "trailer(id=1,sqlId=2)", "", null, false, false, null)
                        .isEmpty());
    }

    @Test
    void adminDeleteLogsWhateverTheHolderOrHealth() throws Exception {
        IsoAnimal dead = animal(2, 3, "pig", null, false);
        List<String> lines =
                AnimalAudit.unregisterLines(
                        dead, "hutch(1,2,0)", "1,2,0", ADMIN, false, false, dead);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).startsWith("event=admin-delete animalId=2"), lines.get(0));
        assertTrue(lines.get(0).contains(" from=hutch(1,2,0) to=deleted player=Ada"), lines.get(0));
    }

    @Test
    void removingByAStaleIdLogsTheAnimalThatLostItsSlot() throws Exception {
        IsoAnimal stale = animal(2, 3, "pig", null, true);
        IsoAnimal owner = animal(99, 3, "cow", null, true);
        List<String> lines =
                AnimalAudit.unregisterLines(stale, "none", "", null, true, false, owner);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).startsWith("event=unregister-other animalId=99 oid=3"));
        assertTrue(lines.get(0).contains(" removed=[animalId=2 oid=3 type=pig"), lines.get(0));
    }

    @Test
    void scopesNestAndRestore() throws Exception {
        assertNull(AnimalAuditContext.actor());
        IsoPlayer player = allocate(IsoPlayer.class);
        set(player, "username", "Cy");
        set(player, "steamId", 42L);

        Frame outer = (Frame) AnimalAudit.transactionEnter(null);
        assertEquals("ItemTransaction", AnimalAuditContext.actor().source());
        Frame inner = AnimalAuditContext.enter(Actor.ofPlayer("ISPickupAnimal", player, false));
        assertEquals(new Actor("ISPickupAnimal", "Cy", "42", false), AnimalAuditContext.actor());
        AnimalAudit.scopeExit(inner);
        assertEquals("ItemTransaction", AnimalAuditContext.actor().source());
        AnimalAudit.scopeExit(outer);
        assertNull(AnimalAuditContext.actor());
    }

    @Test
    void stormTransferNamesItsPlayerWhenNoScopeDoes() throws Exception {
        IsoPlayer player = allocate(IsoPlayer.class);
        set(player, "username", "Dee");
        set(player, "steamId", 43L);
        setStormMover(player);
        try {
            assertEquals(
                    new Actor("StormTransfer", "Dee", "43", false), AnimalAuditContext.actor());
        } finally {
            setStormMover(null);
        }
        assertNull(AnimalAuditContext.actor());
    }

    @Test
    void scopedActorOutranksTheStormTransfer() throws Exception {
        setStormMover(allocate(IsoPlayer.class));
        Frame frame = (Frame) AnimalAudit.transactionEnter(null);
        try {
            assertEquals("ItemTransaction", AnimalAuditContext.actor().source());
        } finally {
            AnimalAudit.scopeExit(frame);
            setStormMover(null);
        }
    }

    private static void setStormMover(IsoPlayer player) throws Exception {
        Field field = StormTransferHandler.class.getDeclaredField("executingPlayer");
        field.setAccessible(true);
        field.set(null, player);
    }

    @Test
    void killInInventoryLogsThePostKillState() throws Exception {
        IsoAnimal hen = animal(6, 8, "hen", null, true);
        setPos(hen, 1F, 2F, 0F);
        Frame frame = AnimalAuditContext.enter(PLAYER);
        frame.event = "kill-in-inventory";
        frame.animal = hen;
        frame.subject = AnimalAudit.subject(hen);
        frame.pos = AnimalAudit.pos(hen);
        frame.from = "item(12)";
        set(hen, "health", 0.0F);
        setPos(hen, 30F, 40F, 0F);
        assertEquals(
                "event=kill-in-inventory animalId=6 oid=8 type=hen breed=- alive=false"
                        + " pos=30,40,0 from=item(12) to=killed player=Bob steamId=7656"
                        + " source=ISPickupAnimal",
                AnimalAudit.actionLine(frame, PLAYER));
        AnimalAudit.scopeExit(frame);
        assertNull(AnimalAuditContext.actor());
    }

    @Test
    void grabbedAndHandHeldAnimalsNameTheirItem() throws Exception {
        IsoAnimal hen = animal(6, 8, "hen", null, true);
        assertEquals("item(?)", AnimalAudit.grabbedItem(hen));
        assertEquals("item(?)", AnimalAudit.handsHolder(null, hen));
        set(hen, "itemId", 321);
        assertEquals("item(321)", AnimalAudit.grabbedItem(hen));
        assertEquals("item(321)", AnimalAudit.handsHolder(allocate(IsoPlayer.class), hen));
    }

    @Test
    void trailerPositionIsTheVehicles() throws Exception {
        BaseVehicle trailer = allocate(BaseVehicle.class);
        setPos(trailer, 500.5F, 600.9F, 0F);
        assertEquals("500,600,0", AnimalAudit.pos(trailer));
    }

    @Test
    void chickenpocalypseLiftsChurnSuppression() {
        AnimalAudit.suppressEnter();
        int saved = AnimalAudit.liftSuppression();
        assertEquals(1, saved);
        assertEquals(0, AnimalAuditContext.state().suppress);
        AnimalAudit.restoreSuppression(saved);
        AnimalAudit.suppressExit();
        assertEquals(0, AnimalAuditContext.state().suppress);
    }

    @Test
    void deleteSnapshotIsClearedAfterwards() throws Exception {
        IsoAnimal a = animal(2, 3, "pig", null, true);
        a.square = square(5, 6, 0);
        a.square.getMovingObjects().add(a);
        AnimalAudit.beforeDelete(a);
        assertSame(a, AnimalAuditContext.state().deleting);
        assertEquals("world", AnimalAuditContext.state().deletingFrom);
        AnimalAudit.afterDelete();
        assertNull(AnimalAuditContext.state().deleting);
    }

    private static IsoAnimal animal(int animalId, int oid, String type, String breed, boolean alive)
            throws Exception {
        IsoAnimal a = allocate(IsoAnimal.class);
        set(a, "animalId", animalId);
        set(a, "onlineId", (short) oid);
        set(a, "type", type);
        set(a, "health", alive ? 1.0F : 0.0F);
        if (breed != null) {
            AnimalBreed b = allocate(AnimalBreed.class);
            b.name = breed;
            AnimalData data = allocate(AnimalData.class);
            data.breed = b;
            set(a, "data", data);
        }
        return a;
    }

    private static void setPos(IsoMovingObject o, float x, float y, float z) throws Exception {
        set(o, "x", x);
        set(o, "y", y);
        set(o, "z", z);
    }

    private static IsoGridSquare square(int x, int y, int z) throws Exception {
        IsoGridSquare sq = allocate(IsoGridSquare.class);
        sq.x = x;
        sq.y = y;
        sq.z = z;
        set(sq, "movingObjects", new ArrayList<IsoMovingObject>());
        return sq;
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (T) ((Unsafe) f.get(null)).allocateInstance(type);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                // keep climbing
            }
        }
        throw new NoSuchFieldException(name + " on " + target.getClass());
    }
}
