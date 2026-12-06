package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Logs animals put down through {@code IsoGridSquare.AddWorldInventoryItem}, and the animal it
 * unregisters when the held animal's online id already belongs to a different animal.
 */
public class IsoGridSquareAnimalDropPatch extends StormClassTransformer {

    static final String TARGET = "zombie.iso.IsoGridSquare";
    static final String ADVICE = IsoGridSquareAnimalDropPatch.class.getName() + "$DropAdvice";

    public IsoGridSquareAnimalDropPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var add =
                ElementMatchers.named("AddWorldInventoryItem")
                        .and(ElementMatchers.takesArguments(6))
                        .and(
                                ElementMatchers.takesArgument(
                                        0,
                                        ElementMatchers.named("zombie.inventory.InventoryItem")));
        PatchTargets.require(
                typePool, TARGET, add, "AddWorldInventoryItem(item, x, y, h, transmit, synch)");
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(add));
    }

    public static class DropAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.Argument(0) Object item) {
            return AnimalAudit.dropEnter(item);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object drop) {
            AnimalAudit.dropExit(drop);
        }
    }
}
