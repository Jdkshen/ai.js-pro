package com.stardust.autojs.rhino;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.Arrays;

/** Adds the native callback boundary to classes produced by Rhino's JavaAdapter. */
final class RhinoJavaAdapterBytecode {
    private static final String JAVA_ADAPTER = "org/mozilla/javascript/JavaAdapter";
    private static final String JAVA_ADAPTER_CLASS = "org.mozilla.javascript.JavaAdapter";
    private static final String CALLBACKS = "com/stardust/autojs/rhino/RhinoJavaCallbacks";
    private static final String ARGUMENTS = "(Lorg/mozilla/javascript/ContextFactory;"
            + "Lorg/mozilla/javascript/Scriptable;Lorg/mozilla/javascript/Function;[Ljava/lang/Object;J";
    private static final String CALL_METHOD = ARGUMENTS + ")Ljava/lang/Object;";
    private static final String CALL_ADAPTER = ARGUMENTS + "Ljava/lang/Class;Z)Ljava/lang/Object;";
    private static final String[] PRIMITIVE_WRAPPERS = {
            "Void", "Boolean", "Character", "Byte", "Short", "Integer", "Float", "Long", "Double"
    };

    private RhinoJavaAdapterBytecode() { }

    static boolean isAdapterName(String name) {
        if (!name.startsWith("adapter") || name.length() == 7) return false;
        for (int i = 7; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    static boolean isRhinoAdapterLoad() {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            if (JAVA_ADAPTER_CLASS.equals(frame.getClassName())
                    && "loadAdapterClass".equals(frame.getMethodName())) return true;
        }
        return false;
    }

    static byte[] rewrite(String name, byte[] classFile) {
        if (!isAdapterName(name)) return classFile;
        ClassReader reader = new ClassReader(classFile);
        if (!reader.getClassName().equals(name)) return classFile;
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        AdapterVisitor visitor = new AdapterVisitor(writer);
        reader.accept(visitor, 0);
        return visitor.changed ? writer.toByteArray() : classFile;
    }

    private static final class AdapterVisitor extends ClassVisitor {
        private boolean runnable;
        private boolean changed;

        AdapterVisitor(ClassVisitor output) {
            super(Opcodes.ASM9, output);
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            runnable = Arrays.asList(interfaces).contains("java/lang/Runnable");
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            MethodVisitor output = super.visitMethod(access, name, descriptor, signature, exceptions);
            Type returnType = Type.getReturnType(descriptor);
            boolean canDefer = runnable && "run".equals(name) && "()V".equals(descriptor);
            return new MethodVisitor(Opcodes.ASM9, output) {
                @Override
                public void visitMethodInsn(int opcode, String owner, String method, String parameters,
                                            boolean isInterface) {
                    if (opcode == Opcodes.INVOKESTATIC && JAVA_ADAPTER.equals(owner)
                            && "callMethod".equals(method) && CALL_METHOD.equals(parameters)) {
                        pushReturnType(output, returnType);
                        output.visitInsn(canDefer ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                        super.visitMethodInsn(opcode, CALLBACKS, "callAdapter", CALL_ADAPTER, false);
                        changed = true;
                        return;
                    }
                    super.visitMethodInsn(opcode, owner, method, parameters, isInterface);
                }
            };
        }
    }

    private static void pushReturnType(MethodVisitor output, Type type) {
        int sort = type.getSort();
        if (sort <= Type.DOUBLE) {
            output.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/" + PRIMITIVE_WRAPPERS[sort],
                    "TYPE", "Ljava/lang/Class;");
        } else {
            output.visitLdcInsn(type);
        }
    }
}
