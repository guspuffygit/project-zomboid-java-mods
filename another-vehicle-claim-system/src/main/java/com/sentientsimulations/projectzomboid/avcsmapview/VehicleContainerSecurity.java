package com.sentientsimulations.projectzomboid.avcsmapview;

import static io.pzstorm.storm.logging.StormLogger.LOGGER;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import se.krka.kahlua.vm.KahluaTable;
import zombie.Lua.LuaManager;
import zombie.characters.IsoPlayer;
import zombie.core.Transaction;
import zombie.core.logger.LoggerManager;
import zombie.core.network.ByteBufferWriter;
import zombie.core.raknet.UdpConnection;
import zombie.inventory.ItemContainer;
import zombie.network.GameServer;
import zombie.network.PacketTypes;
import zombie.network.fields.ContainerID;
import zombie.network.fields.character.PlayerID;
import zombie.network.packets.ItemTransactionPacket;
import zombie.vehicles.BaseVehicle;
import zombie.vehicles.VehiclePart;

/**
 * Server-side AVCS permission gate for taking items out of a claimed vehicle's containers. AVCS's
 * own container enforcement is client Lua only ({@code ISInventoryTransferAction:isValid} plus loot
 * panel filtering). Containers with no door — roof racks, side storage, gloveboxes — have no
 * vanilla gate either, so a modified client, or an honest one whose claim DB has not arrived yet,
 * could empty a claimed vehicle.
 *
 * <p>A client's take-out starts with an {@code ItemTransactionPacket} request. {@link
 * ItemTransactionPacketGuardPatch} answers a blocked request with the vanilla Reject and skips
 * {@code processServer}, so the client's action stops cleanly. The offender is told via the {@code
 * AVCS containerBlocked} client command. {@code RemoveInventoryItemFromContainerPacket} needs no
 * guard because vanilla accepts it only from players with {@code Capability.EditItem}.
 *
 * <p>The ladder mirrors the Lua {@code AVCS.canAccessVehicleContainer}: unclaimed vehicles pass,
 * then {@link AvcsClaimPermissions#isPermitted} (admin, owner, faction/safehouse members), then the
 * {@code AllowOpeningTrunk} public toggle — which covers only trunk containers ({@link
 * #isTrunkContainerPart}), never every container on the vehicle. Any guard failure fails open.
 */
public final class VehicleContainerSecurity {

    private static final long HALO_THROTTLE_NANOS = 2_000_000_000L;
    private static final Map<String, Long> lastNoteByUsername = new ConcurrentHashMap<>();
    private static final String LOG_NAME = "AVCS";
    private static final Set<String> VANILLA_TRUNK_CONTAINERS =
            Set.of("truckbed", "truckbedopen", "trailertrunk");

    private VehicleContainerSecurity() {}

    /**
     * Returns {@code true} when an {@code ItemTransactionPacket} request names a claimed vehicle
     * container the requesting player may not take from. A blocked request has already been
     * answered with the same Reject vanilla sends for an inconsistent transaction, so the caller
     * skips {@code processServer}.
     */
    public static boolean rejectTransactionIfBlocked(Object packetObj, UdpConnection connection) {
        try {
            Object state = transactionField(packetObj, "state");
            if (state == null || !"Request".equals(((Enum<?>) state).name())) {
                return false;
            }
            IsoPlayer player = ((PlayerID) transactionField(packetObj, "playerId")).getPlayer();
            List<?> entries = (List<?>) transactionField(packetObj, "entries");
            for (Object entry : entries) {
                ContainerID sourceId = (ContainerID) field(entry, "sourceId");
                if (block(player, sourceId.getContainer(), "ItemTransactionPacket")) {
                    sendReject((ItemTransactionPacket) packetObj, connection);
                    return true;
                }
            }
        } catch (Throwable t) {
            LOGGER.error("[AVCS] vehicle container guard failed; allowing transaction", t);
        }
        return false;
    }

    private static void sendReject(ItemTransactionPacket packet, UdpConnection connection) {
        packet.setState(Transaction.TransactionState.Reject);
        ByteBufferWriter bbw = connection.startPacket();
        PacketTypes.PacketType.ItemTransaction.doPacket(bbw);
        packet.write(bbw);
        PacketTypes.PacketType.ItemTransaction.send(connection);
    }

    static boolean canAccessContainer(IsoPlayer player, ItemContainer container) {
        ItemContainer outermost = container.getOutermostContainer();
        BaseVehicle vehicle = outermost.getVehicle();
        if (vehicle == null && outermost.getParent() instanceof BaseVehicle parent) {
            vehicle = parent;
        }
        if (vehicle == null) {
            return true;
        }
        String owner = AvcsClaimPermissions.claimedOwner(vehicle);
        if (owner == null) {
            return true;
        }
        if (AvcsClaimPermissions.isPermitted(player, owner)) {
            return true;
        }
        return AvcsClaimPermissions.publicPermission(vehicle, "AllowOpeningTrunk")
                && isTrunkContainerPart(outermost.getVehiclePart());
    }

    /**
     * Vanilla trunk containers plus whatever {@code AVCS.TrunkParts} names, so modded cargo parts
     * can be opted in per server.
     */
    static boolean isTrunkContainerPart(VehiclePart part) {
        if (part == null || part.getId() == null) {
            return false;
        }
        String id = part.getId().toLowerCase();
        if (VANILLA_TRUNK_CONTAINERS.contains(id)) {
            return true;
        }
        for (String s : AvcsClaimPermissions.stringOption("AVCS.TrunkParts").split(";")) {
            if (s.trim().toLowerCase().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean block(IsoPlayer player, ItemContainer container, String packetName) {
        if (player == null || player.getUsername() == null || container == null) {
            return false;
        }
        if (canAccessContainer(player, container)) {
            return false;
        }
        ItemContainer outermost = container.getOutermostContainer();
        BaseVehicle vehicle = outermost.getVehicle();
        if (vehicle == null) {
            vehicle = (BaseVehicle) outermost.getParent();
        }
        VehiclePart part = outermost.getVehiclePart();
        String line =
                "["
                        + (System.currentTimeMillis() / 1000L)
                        + "] Warning: Blocked "
                        + packetName
                        + " on claimed vehicle container ["
                        + player.getUsername()
                        + "] [owner "
                        + AvcsClaimPermissions.claimedOwner(vehicle)
                        + "] ["
                        + vehicle.getScriptName()
                        + "] [part "
                        + (part == null ? "?" : part.getId())
                        + "] ["
                        + (int) Math.floor(vehicle.getX())
                        + ","
                        + (int) Math.floor(vehicle.getY())
                        + "]";
        LoggerManager.getLogger(LOG_NAME).write(line);
        LOGGER.warn("[AVCS] {}", line);
        notifyBlocked(player, vehicle);
        return true;
    }

    private static Object transactionField(Object packet, String name)
            throws ReflectiveOperationException {
        Field f = Class.forName("zombie.core.Transaction").getDeclaredField(name);
        f.setAccessible(true);
        return f.get(packet);
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static void notifyBlocked(IsoPlayer player, BaseVehicle vehicle) {
        String username = player.getUsername();
        long now = System.nanoTime();
        Long last = lastNoteByUsername.get(username);
        if (last != null && now - last < HALO_THROTTLE_NANOS) {
            return;
        }
        lastNoteByUsername.put(username, now);
        KahluaTable args = LuaManager.platform.newTable();
        args.rawset("vehicle", (double) vehicle.getId());
        GameServer.sendServerCommand(player, "AVCS", "containerBlocked", args);
    }
}
