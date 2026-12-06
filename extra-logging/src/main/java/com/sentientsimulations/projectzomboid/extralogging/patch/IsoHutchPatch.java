package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/** Logs player and admin moves into and out of a hutch. */
public class IsoHutchPatch extends StormClassTransformer {

    static final String TARGET = "zombie.iso.objects.IsoHutch";
    static final String ADD_ADVICE = IsoHutchPatch.class.getName() + "$AddAnimalInsideAdvice";
    static final String REMOVE_ADVICE = IsoHutchPatch.class.getName() + "$RemoveAnimalAdvice";

    public IsoHutchPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var add = ElementMatchers.named("addAnimalInside").and(ElementMatchers.takesArguments(2));
        var remove = ElementMatchers.named("removeAnimal").and(ElementMatchers.takesArguments(1));
        PatchTargets.require(typePool, TARGET, add, "addAnimalInside(IsoAnimal, boolean)");
        PatchTargets.require(typePool, TARGET, remove, "removeAnimal(IsoAnimal)");
        return builder.visit(Advice.to(typePool.describe(ADD_ADVICE).resolve(), locator).on(add))
                .visit(Advice.to(typePool.describe(REMOVE_ADVICE).resolve(), locator).on(remove));
    }

    public static class AddAnimalInsideAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static String onEnter(@Advice.Argument(0) Object animal) {
            return AnimalAudit.hutchInEnter(animal);
        }

        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void onExit(
                @Advice.This Object hutch,
                @Advice.Argument(0) Object animal,
                @Advice.Enter String from,
                @Advice.Return boolean added) {
            AnimalAudit.hutchInExit(hutch, animal, from, added);
        }
    }

    public static class RemoveAnimalAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.This Object hutch, @Advice.Argument(0) Object animal) {
            AnimalAudit.hutchOut(hutch, animal);
        }
    }
}
