package com.sentientsimulations.projectzomboid.extralogging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;
import zombie.characters.IsoPlayer;
import zombie.network.fields.IPositional;
import zombie.network.fields.character.ConnectionPlayer;
import zombie.network.packets.NetTimedActionPacket;

/** The position {@code onNetTimedAction} prints, read from the packet's {@code player} field. */
class PositionsTest {

    @Test
    void netTimedActionPacketCarriesAPositionalPlayerField() {
        Field field = findField(NetTimedActionPacket.class, "player");
        assertTrue(
                IPositional.class.isAssignableFrom(field.getType()),
                field.getType() + " must be IPositional");
    }

    @Test
    void connectionPlayerPrintsThePlayersPosition() throws Exception {
        IsoPlayer player = allocate(IsoPlayer.class);
        set(player, "x", 101.5F);
        set(player, "y", 202.25F);
        set(player, "z", 1.0F);
        ConnectionPlayer cp = new ConnectionPlayer();
        cp.setPlayer(player);
        assertEquals("(101.5,202.25,1.0)", Positions.of(cp));
    }

    @Test
    void missingFieldPrintsAPlaceholder() {
        assertEquals("(?)", Positions.of(null));
        assertEquals("(NaN,NaN,NaN)", Positions.of(new ConnectionPlayer()));
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // keep climbing
            }
        }
        throw new AssertionError(name + " not found on " + type);
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (T) ((Unsafe) f.get(null)).allocateInstance(type);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
