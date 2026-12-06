package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Scopes the Storm client's floor drops and placements, which bypass {@code Transaction.update()},
 * so an animal dropped through one names the player.
 */
public class StormTransferPatch extends StormClassTransformer {

    static final String TARGET = "io.pzstorm.storm.transfer.StormTransferHandler";
    static final String DROP_ADVICE = StormTransferPatch.class.getName() + "$FloorDropAdvice";
    static final String PLACE_ADVICE = StormTransferPatch.class.getName() + "$PlacementAdvice";

    public StormTransferPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var drop = ElementMatchers.named("executeFloorDrop").and(ElementMatchers.takesArguments(5));
        var place =
                ElementMatchers.named("executePlacement").and(ElementMatchers.takesArguments(1));
        PatchTargets.require(
                typePool, TARGET, drop, "executeFloorDrop(uuid, PendingTransfer, ...)");
        PatchTargets.require(typePool, TARGET, place, "executePlacement(PendingPlacement)");
        return builder.visit(Advice.to(typePool.describe(DROP_ADVICE).resolve(), locator).on(drop))
                .visit(Advice.to(typePool.describe(PLACE_ADVICE).resolve(), locator).on(place));
    }

    public static class FloorDropAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.Argument(1) Object pending) {
            return AnimalAudit.stormTransferEnter("StormTransfer.floorDrop", pending);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame) {
            AnimalAudit.scopeExit(frame);
        }
    }

    public static class PlacementAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.Argument(0) Object pending) {
            return AnimalAudit.stormTransferEnter("StormTransfer.place", pending);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame) {
            AnimalAudit.scopeExit(frame);
        }
    }
}
