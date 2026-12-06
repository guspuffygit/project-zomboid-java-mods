package com.sentientsimulations.projectzomboid.extralogging.patch;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatcher;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.pool.TypePool;

/**
 * Marks routine animal churn (chunk unload, virtualization, save load, growth) so the audit's
 * catch-all does not log the removals inside it.
 */
public class AnimalChurnPatch extends StormClassTransformer {

    static final String ADVICE = AnimalChurnPatch.class.getName() + "$SuppressAdvice";

    private final ElementMatcher<? super MethodDescription> methods;
    private final String what;

    public AnimalChurnPatch(
            String className, ElementMatcher<? super MethodDescription> methods, String what) {
        super(className);
        this.methods = methods;
        this.what = what;
    }

    public static AnimalChurnPatch populationManager() {
        return new AnimalChurnPatch(
                "zombie.characters.animals.AnimalPopulationManager",
                ElementMatchers.named("removeChunkFromWorld")
                        .or(ElementMatchers.named("virtualizeAnimal")),
                "removeChunkFromWorld / virtualizeAnimal");
    }

    public static AnimalChurnPatch virtualAnimal() {
        return new AnimalChurnPatch(
                "zombie.characters.animals.VirtualAnimal",
                ElementMatchers.named("load").and(ElementMatchers.takesArguments(2)),
                "load(ByteBuffer, int)");
    }

    public static AnimalChurnPatch animalData() {
        return new AnimalChurnPatch(
                "zombie.characters.animals.datas.AnimalData",
                ElementMatchers.named("grow").and(ElementMatchers.takesArguments(1)),
                "grow(String)");
    }

    @Override
    public DynamicType.Builder<Object> dynamicType(
            ClassFileLocator locator, TypePool typePool, DynamicType.Builder<Object> builder) {
        PatchTargets.require(typePool, className, methods, what);
        return builder.visit(Advice.to(typePool.describe(ADVICE).resolve(), locator).on(methods));
    }

    public static class SuppressAdvice {

        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void onEnter() {
            AnimalAudit.suppressEnter();
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void onExit() {
            AnimalAudit.suppressExit();
        }
    }
}
