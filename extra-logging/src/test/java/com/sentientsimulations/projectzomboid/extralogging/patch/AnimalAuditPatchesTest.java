package com.sentientsimulations.projectzomboid.extralogging.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sentientsimulations.projectzomboid.extralogging.animal.AnimalAudit;
import io.pzstorm.storm.core.StormClassTransformer;
import java.io.InputStream;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;

/**
 * Weaves every animal-audit patch against the real game class bytes and checks that each hooked
 * method now calls the expected {@link AnimalAudit} entry point, and that nothing else does.
 */
class AnimalAuditPatchesTest {

    private static final String AUDIT = AnimalAudit.class.getName().replace('.', '/');

    @Test
    void inventoryItemSetAnimal() throws Exception {
        byte[] woven = weave(new AnimalInventoryItemPatch());
        assertCalls(woven, "setAnimal", "onSetAnimal");
        assertEquals(1, countCalls(woven, null, null), "only setAnimal is hooked");
    }

    @Test
    void gridSquareDropWrapsTheSixArgOverload() throws Exception {
        byte[] woven = weave(new IsoGridSquareAnimalDropPatch());
        assertCalls(woven, "AddWorldInventoryItem", "dropEnter");
        assertCalls(woven, "AddWorldInventoryItem", "dropExit");
        assertEquals(1, countCalls(woven, null, "dropEnter"), "only one overload is hooked");
    }

    @Test
    void hutchInAndOut() throws Exception {
        byte[] woven = weave(new IsoHutchPatch());
        assertCalls(woven, "addAnimalInside", "hutchInEnter");
        assertCalls(woven, "addAnimalInside", "hutchInExit");
        assertCalls(woven, "removeAnimal", "hutchOut");
        assertEquals(1, countCalls(woven, null, "hutchInEnter"), "only the 2-arg add is hooked");
    }

    @Test
    void vehicleTrailerMovesKeepPermanentlyRemove() throws Exception {
        byte[] woven = weave(new BaseVehiclePatch());
        assertCalls(woven, "addAnimalInTrailer", "trailerIn");
        assertCalls(woven, "addAnimalFromHandsInTrailer", "trailerIn");
        assertCalls(woven, "removeAnimalFromTrailer", "trailerOutEnter");
        assertCalls(woven, "removeAnimalFromTrailer", "trailerOutExit");
        assertEquals(
                2, countCalls(woven, null, "trailerIn"), "corpse overloads must stay unhooked");
        assertTrue(
                countCalls(
                                woven,
                                "permanentlyRemove",
                                null,
                                "com/sentientsimulations/projectzomboid/extralogging/VehicleRemovalHandler")
                        >= 1);
    }

    @Test
    void timedActionPerformIsScoped() throws Exception {
        byte[] woven = weave(new NetTimedActionPatch());
        assertCalls(woven, "perform", "actionEnter");
        assertCalls(woven, "perform", "actionExit");
    }

    @Test
    void transactionUpdateIsScoped() throws Exception {
        byte[] woven = weave(new TransactionPatch());
        assertCalls(woven, "update", "transactionEnter");
        assertCalls(woven, "update", "scopeExit");
    }

    @Test
    void stormTransferDropAndPlacementAreScoped() throws Exception {
        byte[] woven = weave(new StormTransferPatch());
        assertCalls(woven, "executeFloorDrop", "stormTransferEnter");
        assertCalls(woven, "executeFloorDrop", "scopeExit");
        assertCalls(woven, "executePlacement", "stormTransferEnter");
        assertCalls(woven, "executePlacement", "scopeExit");
        assertEquals(2, countCalls(woven, null, "stormTransferEnter"));
    }

    @Test
    void animalUpdatePacketParseIsAdminScoped() throws Exception {
        byte[] woven = weave(new AnimalUpdatePacketPatch());
        assertCalls(woven, "parse", "adminPacketEnter");
        assertCalls(woven, "parse", "scopeExit");
    }

    @Test
    void instanceManagerRemoveRemoveAnimalsAndStop() throws Exception {
        byte[] woven = weave(new AnimalInstanceManagerPatch());
        assertCalls(woven, "remove", "onUnregister");
        assertCalls(woven, "removeAnimals", "removeAllEnter");
        assertCalls(woven, "removeAnimals", "removeAllExit");
        assertCalls(woven, "stop", "suppressEnter");
        assertCalls(woven, "stop", "suppressExit");
    }

    @Test
    void churnPatchesSuppressTheirMethods() throws Exception {
        byte[] population = weave(AnimalChurnPatch.populationManager());
        assertCalls(population, "removeChunkFromWorld", "suppressEnter");
        assertCalls(population, "virtualizeAnimal", "suppressEnter");
        assertCalls(population, "virtualizeAnimal", "suppressExit");

        byte[] virtual = weave(AnimalChurnPatch.virtualAnimal());
        assertCalls(virtual, "load", "suppressEnter");
        assertCalls(virtual, "load", "suppressExit");

        byte[] data = weave(AnimalChurnPatch.animalData());
        assertCalls(data, "grow", "suppressEnter");
        assertCalls(data, "grow", "suppressExit");
    }

    @Test
    void isoAnimalDeleteAndChickenpocalypse() throws Exception {
        byte[] woven = weave(new IsoAnimalPatch());
        assertCalls(woven, "delete", "beforeDelete");
        assertCalls(woven, "delete", "afterDelete");
        assertCalls(woven, "checkForChickenpocalypse", "liftSuppression");
        assertCalls(woven, "checkForChickenpocalypse", "restoreSuppression");
        assertEquals(0, countCalls(woven, "remove", null), "remove() reaches delete() itself");
    }

    private static byte[] weave(StormClassTransformer patch) throws Exception {
        byte[] raw = readClassBytes(patch.getClassName());
        assertEquals(0, countCalls(raw, null, null), patch.getClassName() + " starts unhooked");
        byte[] woven = patch.transform(raw);
        assertNotNull(woven);
        return woven;
    }

    private static void assertCalls(byte[] woven, String method, String auditMethod) {
        assertTrue(
                countCalls(woven, method, auditMethod) >= 1,
                method + " must call AnimalAudit." + auditMethod);
    }

    private static byte[] readClassBytes(String className) throws Exception {
        String resource = "/" + className.replace('.', '/') + ".class";
        try (InputStream is = AnimalAuditPatchesTest.class.getResourceAsStream(resource)) {
            assertNotNull(is, resource + " must be on the test classpath");
            return is.readAllBytes();
        }
    }

    private static int countCalls(byte[] classBytes, String method, String calledName) {
        return countCalls(classBytes, method, calledName, AUDIT);
    }

    private static int countCalls(
            byte[] classBytes, String method, String calledName, String helperOwner) {
        int[] hits = new int[1];
        new ClassReader(classBytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                if (method != null && !method.equals(name)) {
                                    return null;
                                }
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitMethodInsn(
                                            int opcode,
                                            String owner,
                                            String mName,
                                            String mDesc,
                                            boolean isInterface) {
                                        if (helperOwner.equals(owner)
                                                && (calledName == null
                                                        || calledName.equals(mName))) {
                                            hits[0]++;
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return hits[0];
    }
}
