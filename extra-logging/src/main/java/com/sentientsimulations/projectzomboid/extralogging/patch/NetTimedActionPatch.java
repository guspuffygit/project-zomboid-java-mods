package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Scopes each server-side timed action {@code complete()} so animal moves inside it name the player
 * and action, and logs completed {@code ISKillAnimalInInventory} and {@code ISButcherAnimal}.
 */
public class NetTimedActionPatch extends StormClassTransformer {

    static final String TARGET = "zombie.core.NetTimedAction";
    static final String ADVICE = NetTimedActionPatch.class.getName() + "$PerformAdvice";

    public NetTimedActionPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var perform = ElementMatchers.named("perform").and(ElementMatchers.takesArguments(0));
        PatchTargets.require(typePool, TARGET, perform, "perform()");
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(perform));
    }

    public static class PerformAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(
                @Advice.FieldValue("type") String type,
                @Advice.FieldValue("action") Object action) {
            return AnimalAudit.actionEnter(type, action);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame, @Advice.Return boolean completed) {
            AnimalAudit.actionExit(frame, completed);
        }
    }
}
