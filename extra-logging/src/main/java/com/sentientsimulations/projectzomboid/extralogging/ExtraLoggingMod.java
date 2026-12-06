package com.sentientsimulations.projectzomboid.extralogging;

import static io.pzstorm.storm.logging.StormLogger.LOGGER;

import com.sentientsimulations.projectzomboid.extralogging.containerhistory.ContainerHistoryHandler;
import com.sentientsimulations.projectzomboid.extralogging.containerhistory.QueryContainerHistoryHandler;
import com.sentientsimulations.projectzomboid.extralogging.patch.*;
import io.pzstorm.storm.animal.AnimalDeathCauses;
import io.pzstorm.storm.core.StormClassTransformer;
import io.pzstorm.storm.event.core.StormEventDispatcher;
import io.pzstorm.storm.event.core.SubscribeEvent;
import io.pzstorm.storm.event.lua.OnAnimalDeathEvent;
import io.pzstorm.storm.event.lua.OnPlayerDeathEvent;
import io.pzstorm.storm.event.packet.*;
import io.pzstorm.storm.event.zomboid.OnItemTransferCompletedEvent;
import io.pzstorm.storm.event.zomboid.OnPlayerEnterWorldEvent;
import io.pzstorm.storm.event.zomboid.OnPlayerLeaveWorldEvent;
import io.pzstorm.storm.mod.ZomboidMod;
import io.pzstorm.storm.util.StormEnv;
import java.util.ArrayList;
import java.util.List;

public class ExtraLoggingMod implements ZomboidMod {

    @Override
    public void registerEventHandlers() {
        if (StormEnv.isStormServer()) {
            LOGGER.debug("Registering event handler for {}", ExtraLoggingMod.class.getName());
            StormEventDispatcher.registerEventHandler(this);
            StormEventDispatcher.registerEventHandler(QueryContainerHistoryHandler.class);
        }
    }

    @Override
    public List<StormClassTransformer> getClassTransformers() {
        if (!StormEnv.isStormServer()) {
            return List.of(
                    new PvpShotIdleStatePatch(),
                    new PvpShotDoAttackPatch(),
                    new PvpShotCombatManagerPatch(),
                    new PvpShotAimResetPatch());
        }

        List<StormClassTransformer> transformers = new ArrayList<>();
        transformers.add(new ServerWorldDatabasePatch());
        transformers.add(new GameServerPatch());
        transformers.add(new ItemPickerJavaPatch());
        transformers.add(new BaseVehiclePatch());
        transformers.add(new VehicleManagerPatch());
        transformers.add(new VehiclesDB2Patch());
        transformers.add(new IsoAnimalPatch());
        transformers.add(new AnimalInventoryItemPatch());
        transformers.add(new IsoGridSquareAnimalDropPatch());
        transformers.add(new IsoHutchPatch());
        transformers.add(new NetTimedActionPatch());
        transformers.add(new TransactionPatch());
        transformers.add(new StormTransferPatch());
        transformers.add(new AnimalUpdatePacketPatch());
        transformers.add(new AnimalInstanceManagerPatch());
        transformers.add(AnimalChurnPatch.populationManager());
        transformers.add(AnimalChurnPatch.virtualAnimal());
        transformers.add(AnimalChurnPatch.animalData());
        transformers.add(new PvpHitParsePatch());
        transformers.add(new PvpHitProcessPatch());
        transformers.add(new PvpHitBodyDamagePatch());

        return transformers;
    }

    // Player connection events

    @SubscribeEvent
    public void onPlayerEnterWorld(OnPlayerEnterWorldEvent event) {
        PlayerConnectionEventHandler.onPlayerEnterWorld(event);
    }

    @SubscribeEvent
    public void onPlayerLeaveWorld(OnPlayerLeaveWorldEvent event) {
        PlayerConnectionEventHandler.onPlayerLeaveWorld(event);
    }

    // Death events

    @SubscribeEvent
    public void onPlayerDeath(OnPlayerDeathEvent event) {
        DeathEventHandler.onPlayerDeath(event.player);
    }

    @SubscribeEvent
    public void onAnimalDeath(OnAnimalDeathEvent event) {
        AnimalDeathEventHandler.onAnimalDeath(
                event.animal,
                new AnimalDeathCauses.Verdict(event.cause, event.killer, event.fatalDrop));
    }

    // Item events

    @SubscribeEvent
    public void onItemTransaction(ItemTransactionPacketEvent event) {
        ItemEventHandler.onItemTransaction(event);
    }

    @SubscribeEvent
    public void onBuildAction(BuildActionPacketEvent event) {
        ItemEventHandler.onBuildAction(event);
    }

    @SubscribeEvent
    public void onNetTimedAction(NetTimedActionPacketEvent event) {
        ItemEventHandler.onNetTimedAction(event);
    }

    @SubscribeEvent
    public void onPlayerDropHeldItems(PlayerDropHeldItemsPacketEvent event) {
        ItemEventHandler.onPlayerDropHeldItems(event);
    }

    @SubscribeEvent
    public void onSledgehammerDestroy(SledgehammerDestroyPacketEvent event) {
        ItemEventHandler.onSledgehammerDestroy(event);
    }

    @SubscribeEvent
    public void onSmashWindow(SmashWindowPacketEvent event) {
        ItemEventHandler.onSmashWindow(event);
    }

    // Safehouse events

    @SubscribeEvent
    public void onSafehouseClaim(SafehouseClaimPacketEvent event) {
        SafehouseEventHandler.onSafehouseClaim(event);
    }

    @SubscribeEvent
    public void onSafehouseRelease(SafehouseReleasePacketEvent event) {
        SafehouseEventHandler.onSafehouseRelease(event);
    }

    @SubscribeEvent
    public void onSafehouseChangeOwner(SafehouseChangeOwnerPacketEvent event) {
        SafehouseEventHandler.onSafehouseChangeOwner(event);
    }

    @SubscribeEvent
    public void onSafehouseChangeMember(SafehouseChangeMemberPacketEvent event) {
        SafehouseEventHandler.onSafehouseChangeMember(event);
    }

    @SubscribeEvent
    public void onSafehouseInvite(SafehouseInvitePacketEvent event) {
        SafehouseEventHandler.onSafehouseInvite(event);
    }

    @SubscribeEvent
    public void onSafehouseAccept(SafehouseAcceptPacketEvent event) {
        SafehouseEventHandler.onSafehouseAccept(event);
    }

    @SubscribeEvent
    public void onSafehouseChangeRespawn(SafehouseChangeRespawnPacketEvent event) {
        SafehouseEventHandler.onSafehouseChangeRespawn(event);
    }

    @SubscribeEvent
    public void onSafehouseChangeTitle(SafehouseChangeTitlePacketEvent event) {
        SafehouseEventHandler.onSafehouseChangeTitle(event);
    }

    @SubscribeEvent
    public void onSafezoneClaim(SafezoneClaimPacketEvent event) {
        SafehouseEventHandler.onSafezoneClaim(event);
    }

    // Vehicle Events

    @SubscribeEvent
    public void onPlayerHitVehicle(PlayerHitVehiclePacketEvent event) {
        VehicleEventHandler.onPlayerHitVehicle(event);
    }

    // Container history

    @SubscribeEvent
    public void onItemTransferCompleted(OnItemTransferCompletedEvent event) {
        ItemEventHandler.onItemTransferCompleted(event);
        ContainerHistoryHandler.onItemTransferCompleted(event);
    }
}
