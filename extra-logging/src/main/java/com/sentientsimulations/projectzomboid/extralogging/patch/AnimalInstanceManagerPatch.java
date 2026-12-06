package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Audits every {@code AnimalInstanceManager.remove}, counts the {@code /remove animals} wipe as one
 * line, and keeps shutdown's {@code stop()} out of the log.
 */
public class AnimalInstanceManagerPatch extends StormClassTransformer {

    static final String TARGET = "zombie.popman.animal.AnimalInstanceManager";
    static final String REMOVE_ADVICE =
            AnimalInstanceManagerPatch.class.getName() + "$RemoveAdvice";
    static final String REMOVE_ALL_ADVICE =
            AnimalInstanceManagerPatch.class.getName() + "$RemoveAnimalsAdvice";
    static final String SUPPRESS_ADVICE = AnimalChurnPatch.ADVICE;

    public AnimalInstanceManagerPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var remove = ElementMatchers.named("remove").and(ElementMatchers.takesArguments(1));
        var removeAll =
                ElementMatchers.named("removeAnimals").and(ElementMatchers.takesArguments(1));
        var stop = ElementMatchers.named("stop").and(ElementMatchers.takesArguments(0));
        PatchTargets.require(typePool, TARGET, remove, "remove(IsoAnimal)");
        PatchTargets.require(typePool, TARGET, removeAll, "removeAnimals(UdpConnection)");
        PatchTargets.require(typePool, TARGET, stop, "stop()");
        return builder.visit(
                        Advice.to(typePool.describe(REMOVE_ADVICE).resolve(), locator).on(remove))
                .visit(
                        Advice.to(typePool.describe(REMOVE_ALL_ADVICE).resolve(), locator)
                                .on(removeAll))
                .visit(Advice.to(typePool.describe(SUPPRESS_ADVICE).resolve(), locator).on(stop));
    }

    public static class RemoveAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.Argument(0) Object animal) {
            AnimalAudit.onUnregister(animal);
        }
    }

    public static class RemoveAnimalsAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.Argument(0) Object connection) {
            return AnimalAudit.removeAllEnter(connection);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame) {
            AnimalAudit.removeAllExit(frame);
        }
    }
}
