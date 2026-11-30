package com.sentientsimulations.projectzomboid.guspuffyatfpatches.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;

/**
 * Weaves the guard into the real {@code ObjectModDataPacket} bytes and checks both calls landed.
 */
class DrugStateUploadGuardPatchWeaveTest {

    @Test
    void wrapsParseOnly() throws Exception {
        DrugStateUploadGuardPatch patch = new DrugStateUploadGuardPatch();
        byte[] woven = patch.transform(rawClass(patch.getClassName()));

        new ClassLoader(getClass().getClassLoader()) {
            Class<?> define(String name, byte[] bytes) {
                return defineClass(name, bytes, 0, bytes.length);
            }
        }.define(patch.getClassName(), woven).getDeclaredMethods();

        List<String> calls = guardCalls(woven);
        assertEquals("parse.capture", calls.get(0));
        assertFalse(calls.stream().anyMatch(call -> !call.startsWith("parse.")));
        assertTrue(calls.contains("parse.restore"));
    }

    private static List<String> guardCalls(byte[] bytes) {
        List<String> calls = new ArrayList<>();
        new ClassReader(bytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String method,
                                    String desc,
                                    String sig,
                                    String[] ex) {
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitMethodInsn(
                                            int opcode,
                                            String owner,
                                            String name,
                                            String descriptor,
                                            boolean isInterface) {
                                        if (owner.endsWith("/DrugStateUploadGuard")) {
                                            calls.add(method + "." + name);
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return calls;
    }

    private static byte[] rawClass(String className) throws Exception {
        String resource = "/" + className.replace('.', '/') + ".class";
        try (InputStream in =
                DrugStateUploadGuardPatchWeaveTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " not on test classpath");
            }
            return in.readAllBytes();
        }
    }
}
