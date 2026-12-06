package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/** Logs animals that become inventory items ({@code AnimalInventoryItem.setAnimal}). */
public class AnimalInventoryItemPatch extends StormClassTransformer {

    static final String TARGET = "zombie.inventory.types.AnimalInventoryItem";
    static final String ADVICE = AnimalInventoryItemPatch.class.getName() + "$SetAnimalAdvice";

    public AnimalInventoryItemPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var setAnimal = ElementMatchers.named("setAnimal").and(ElementMatchers.takesArguments(1));
        PatchTargets.require(typePool, TARGET, setAnimal, "setAnimal(IsoAnimal)");
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(setAnimal));
    }

    public static class SetAnimalAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter(@Advice.This Object item, @Advice.Argument(0) Object animal) {
            AnimalAudit.onSetAnimal(item, animal);
        }
    }
}
