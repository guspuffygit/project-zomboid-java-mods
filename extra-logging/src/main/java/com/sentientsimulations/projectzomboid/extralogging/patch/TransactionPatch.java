package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/** Scopes item transactions so an animal dropped through one names the player. */
public class TransactionPatch extends StormClassTransformer {

    static final String TARGET = "zombie.core.Transaction";
    static final String ADVICE = TransactionPatch.class.getName() + "$UpdateAdvice";

    public TransactionPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var update = ElementMatchers.named("update").and(ElementMatchers.takesArguments(0));
        PatchTargets.require(typePool, TARGET, update, "update()");
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(update));
    }

    public static class UpdateAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.FieldValue("player") Object player) {
            return AnimalAudit.transactionEnter(player);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame) {
            AnimalAudit.scopeExit(frame);
        }
    }
}
