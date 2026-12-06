package com.sentientsimulations.projectzomboid.extralogging.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.InputStream;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;

/** Storm records the fatal health drop, so this patch must leave {@code setHealth} alone. */
class IsoAnimalPatchTest {

    @Test
    void leavesSetHealthUntouched() throws Exception {
        IsoAnimalPatch patch = new IsoAnimalPatch();
        byte[] raw = readClassBytes(patch.getClassName());
        byte[] woven = patch.transform(raw);
        assertNotNull(woven);
        assertEquals(countCalls(raw, "setHealth"), countCalls(woven, "setHealth"));
    }

    private static byte[] readClassBytes(String className) throws Exception {
        String resource = "/" + className.replace('.', '/') + ".class";
        try (InputStream is = IsoAnimalPatchTest.class.getResourceAsStream(resource)) {
            assertNotNull(is, resource + " must be on the test classpath");
            return is.readAllBytes();
        }
    }

    private static int countCalls(byte[] classBytes, String method) {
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
                                if (!method.equals(name)) {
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
                                        hits[0]++;
                                    }
                                };
                            }
                        },
                        0);
        return hits[0];
    }
}
