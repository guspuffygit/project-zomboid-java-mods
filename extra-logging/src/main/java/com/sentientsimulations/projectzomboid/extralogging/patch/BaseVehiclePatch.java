package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.VehicleRemovalHandler;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Logs every {@code BaseVehicle.permanentlyRemove()} before the vehicle leaves the world, and
 * audits live animals moving into and out of a trailer.
 */
public class BaseVehiclePatch extends StormClassTransformer {

    static final String TARGET = "zombie.vehicles.BaseVehicle";
    static final String ANIMAL = "zombie.characters.animals.IsoAnimal";
    static final String TRAILER_IN_ADVICE = BaseVehiclePatch.class.getName() + "$TrailerInAdvice";
    static final String HANDS_IN_ADVICE = BaseVehiclePatch.class.getName() + "$HandsInAdvice";
    static final String TRAILER_OUT_ADVICE = BaseVehiclePatch.class.getName() + "$TrailerOutAdvice";

    public BaseVehiclePatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var trailerIn =
                ElementMatchers.named("addAnimalInTrailer")
                        .and(ElementMatchers.takesArguments(1))
                        .and(ElementMatchers.takesArgument(0, ElementMatchers.named(ANIMAL)));
        var handsIn =
                ElementMatchers.named("addAnimalFromHandsInTrailer")
                        .and(ElementMatchers.takesArguments(2))
                        .and(ElementMatchers.takesArgument(0, ElementMatchers.named(ANIMAL)));
        var trailerOut =
                ElementMatchers.named("removeAnimalFromTrailer")
                        .and(ElementMatchers.takesArguments(1));
        PatchTargets.require(typePool, TARGET, trailerIn, "addAnimalInTrailer(IsoAnimal)");
        PatchTargets.require(
                typePool, TARGET, handsIn, "addAnimalFromHandsInTrailer(IsoAnimal, IsoPlayer)");
        PatchTargets.require(typePool, TARGET, trailerOut, "removeAnimalFromTrailer(IsoAnimal)");
        return builder.visit(
                        Advice.to(PermanentlyRemoveAdvice.class)
                                .on(ElementMatchers.named("permanentlyRemove")))
                .visit(
                        Advice.to(typePool.describe(TRAILER_IN_ADVICE).resolve(), locator)
                                .on(trailerIn))
                .visit(Advice.to(typePool.describe(HANDS_IN_ADVICE).resolve(), locator).on(handsIn))
                .visit(
                        Advice.to(typePool.describe(TRAILER_OUT_ADVICE).resolve(), locator)
                                .on(trailerOut));
    }

    public static class PermanentlyRemoveAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.This Object vehicle) {
            VehicleRemovalHandler.onPermanentlyRemove(vehicle);
        }
    }

    public static class TrailerInAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.This Object vehicle, @Advice.Argument(0) Object animal) {
            AnimalAudit.trailerIn(vehicle, animal, null);
        }
    }

    public static class HandsInAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(
                @Advice.This Object vehicle,
                @Advice.Argument(0) Object animal,
                @Advice.Argument(1) Object player) {
            AnimalAudit.trailerIn(vehicle, animal, player);
        }
    }

    public static class TrailerOutAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static String onEnter(@Advice.This Object vehicle) {
            return AnimalAudit.trailerOutEnter(vehicle);
        }

        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void onExit(
                @Advice.Argument(0) Object animal,
                @Advice.Enter String from,
                @Advice.Return Object result) {
            AnimalAudit.trailerOutExit(animal, from, result);
        }
    }
}
