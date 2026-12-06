package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalFatalHealthDrop;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Wraps {@code IsoAnimal.setHealth(float)} so {@link AnimalFatalHealthDrop} sees every health write
 * and stores the calling path of the first fatal one. Observation only; the health write is
 * untouched. Sits beside Storm's own {@code AnimalDeathBypassPatch} seams on the same class.
 *
 * <p>Also feeds the animal audit. {@code delete()} records where the animal was before it leaves
 * its square, and {@code checkForChickenpocalypse} lifts churn suppression, because its deletes are
 * never routine even when they run inside {@code grow}.
 *
 * <p>Re-validate on game updates: assumes {@code setHealth(float)} stays the single override every
 * animal health drain routes through.
 */
public class IsoAnimalPatch extends StormClassTransformer {

    static final String TARGET = "zombie.characters.animals.IsoAnimal";
    static final String ADVICE = IsoAnimalPatch.class.getName() + "$SetHealthAdvice";
    static final String DELETE_ADVICE = IsoAnimalPatch.class.getName() + "$DeleteAdvice";
    static final String CHICKENPOCALYPSE_ADVICE =
            IsoAnimalPatch.class.getName() + "$ChickenpocalypseAdvice";

    public IsoAnimalPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var delete = ElementMatchers.named("delete").and(ElementMatchers.takesArguments(0));
        var chickenpocalypse =
                ElementMatchers.named("checkForChickenpocalypse")
                        .and(ElementMatchers.takesArguments(1));
        PatchTargets.require(typePool, TARGET, delete, "delete()");
        PatchTargets.require(
                typePool, TARGET, chickenpocalypse, "checkForChickenpocalypse(IsoAnimal)");
        return builder.visit(
                        Advice.to(typePool.describe(ADVICE).resolve(), locator)
                                .on(
                                        ElementMatchers.named("setHealth")
                                                .and(ElementMatchers.takesArguments(float.class))))
                .visit(Advice.to(typePool.describe(DELETE_ADVICE).resolve(), locator).on(delete))
                .visit(
                        Advice.to(typePool.describe(CHICKENPOCALYPSE_ADVICE).resolve(), locator)
                                .on(chickenpocalypse));
    }

    public static class SetHealthAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static float onEnter(@Advice.This Object self) {
            return AnimalFatalHealthDrop.healthBefore(self);
        }

        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void onExit(@Advice.This Object self, @Advice.Enter float before) {
            AnimalFatalHealthDrop.afterSet(self, before);
        }
    }

    public static class DeleteAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.This Object self) {
            AnimalAudit.beforeDelete(self);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit() {
            AnimalAudit.afterDelete();
        }
    }

    public static class ChickenpocalypseAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static int onEnter() {
            return AnimalAudit.liftSuppression();
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter int saved) {
            AnimalAudit.restoreSuppression(saved);
        }
    }
}
