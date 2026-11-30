package com.sentientsimulations.projectzomboid.guspuffyatfpatches.patch;

import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Keeps Drugs of '93 server state when a client uploads its modData. {@code
 * ObjectModDataPacket.parse} replaces the player's whole table with the client's copy. {@code
 * ATFPatches_DrugsOf93ModDataSync.lua} stops pushing the full table to clients every game minute,
 * so that copy now carries old drug timestamps. An old toxicity timestamp would clear toxicity
 * twice, and an old overdose timestamp could roll for death again. Clients never author these keys.
 */
public class DrugStateUploadGuardPatch extends StormClassTransformer {

    private static final String PKG =
            "com.sentientsimulations.projectzomboid.guspuffyatfpatches.advice.";

    public DrugStateUploadGuardPatch() {
        super("zombie.network.packets.ObjectModDataPacket");
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        return builder.visit(
                Advice.to(typePool.describe(PKG + "DrugStateUploadGuardAdvice").resolve(), locator)
                        .on(ElementMatchers.named("parse").and(ElementMatchers.takesArguments(2))));
    }
}
