package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Marks the deletes in {@code AnimalUpdatePacket.parse} as admin deletes, since the server only
 * honours them from a connection with the {@code AnimalCheats} capability.
 */
public class AnimalUpdatePacketPatch extends StormClassTransformer {

    static final String TARGET = "zombie.network.packets.character.AnimalUpdatePacket";
    static final String ADVICE = AnimalUpdatePacketPatch.class.getName() + "$ParseAdvice";

    public AnimalUpdatePacketPatch() {
        super(TARGET);
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        var parse = ElementMatchers.named("parse").and(ElementMatchers.takesArguments(2));
        PatchTargets.require(typePool, TARGET, parse, "parse(ByteBufferReader, IConnection)");
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(parse));
    }

    public static class ParseAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object onEnter(@Advice.Argument(1) Object connection) {
            return AnimalAudit.adminPacketEnter(connection);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit(@Advice.Enter Object frame) {
            AnimalAudit.scopeExit(frame);
        }
    }
}
