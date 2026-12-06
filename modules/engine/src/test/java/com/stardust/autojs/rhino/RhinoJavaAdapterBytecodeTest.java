package com.stardust.autojs.rhino;

import org.junit.Test;
import org.mozilla.javascript.JavaAdapter;
import org.mozilla.javascript.ObjToIntMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class RhinoJavaAdapterBytecodeTest {
    public interface Listener {
        boolean checked();
        short code();
        char key();
        String text();
        int[] values();
    }

    public interface OtherRunMethod {
        void run();
    }

    @Test
    public void preservesNativeTypesAndOnlyMarksRunnableRunDeferrable() throws Exception {
        byte[] original = adapter("adapter1", Runnable.class, Listener.class);
        byte[] instrumented = RhinoJavaAdapterBytecode.rewrite("adapter1", original);
        Map<String, String> calls = adapterCalls(instrumented);

        assertEquals(6, calls.size());
        assertEquals("java/lang/Boolean:false", calls.get("checked"));
        assertEquals("java/lang/Short:false", calls.get("code"));
        assertEquals("java/lang/Character:false", calls.get("key"));
        assertEquals("java/lang/String:false", calls.get("text"));
        assertEquals("[I:false", calls.get("values"));
        assertEquals("java/lang/Void:true", calls.get("run"));

        Class<?> loaded = new ClassLoader(getClass().getClassLoader()) {
            Class<?> loadGenerated() {
                return defineClass("adapter1", instrumented, 0, instrumented.length);
            }
        }.loadGenerated();
        assertTrue(Listener.class.isAssignableFrom(loaded));
        assertTrue(Runnable.class.isAssignableFrom(loaded));
        assertEquals(boolean.class, loaded.getDeclaredMethod("checked").getReturnType());
        assertEquals(void.class, loaded.getDeclaredMethod("run").getReturnType());
    }

    @Test
    public void leavesUnrelatedClassesAndRunnableLookalikesAlone() {
        byte[] other = adapter("ByUser", Listener.class);
        assertSame(other, RhinoJavaAdapterBytecode.rewrite("ByUser", other));
        assertSame(other, RhinoJavaAdapterBytecode.rewrite("adapter1", other));

        byte[] lookalike = adapter("adapter2", OtherRunMethod.class);
        Map<String, String> calls = adapterCalls(RhinoJavaAdapterBytecode.rewrite("adapter2", lookalike));
        assertEquals("java/lang/Void:false", calls.get("run"));
    }

    private static byte[] adapter(String name, Class<?>... interfaces) {
        return JavaAdapter.createAdapterCode(new ObjToIntMap(), name, Object.class, interfaces, null);
    }

    private static Map<String, String> adapterCalls(byte[] classFile) {
        Map<String, String> calls = new HashMap<>();
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private String type;
                    private boolean canDefer;

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                        if (opcode == Opcodes.GETSTATIC && "TYPE".equals(field)) type = owner;
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof Type) type = ((Type) value).getInternalName();
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (opcode == Opcodes.ICONST_0 || opcode == Opcodes.ICONST_1) {
                            canDefer = opcode == Opcodes.ICONST_1;
                        }
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method,
                                                String desc, boolean isInterface) {
                        if ("callAdapter".equals(method)) {
                            assertEquals(Opcodes.INVOKESTATIC, opcode);
                            assertEquals("com/stardust/autojs/rhino/RhinoJavaCallbacks", owner);
                            assertTrue(desc.endsWith("JLjava/lang/Class;Z)Ljava/lang/Object;"));
                            calls.put(name, type + ":" + canDefer);
                        }
                    }
                };
            }
        }, 0);
        return calls;
    }
}
