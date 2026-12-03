package com.stardust.autojs.components;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Native path compatibility for Android versions hiding BaseDexClassLoader.addNativePath. */
final class HostNativeLibraryPath {
    private HostNativeLibraryPath() { }

    static void install(ClassLoader owner, File directory, String shortName, File expected, Method find) throws Exception {
        Object hostPathList = field(owner.getClass(), "pathList").get(owner);
        // No SDK classes or native code are loaded in this temporary loader. Its public
        // constructor builds the platform's real NativeLibraryElements for the same directory.
        Class<?> type = Class.forName("dalvik.system.PathClassLoader");
        ClassLoader donor = (ClassLoader) type.getConstructor(String.class, String.class, ClassLoader.class)
                .newInstance("", directory.getCanonicalPath(), owner);
        Object donorPathList = field(donor.getClass(), "pathList").get(donor);
        try (Patch patch = merge(hostPathList, donorPathList, directory)) {
            Object resolved = find.invoke(owner, shortName);
            if (resolved == null || !expected.equals(new File(String.valueOf(resolved)).getCanonicalFile())) {
                throw new IOException("native elements 安装后 findLibrary 仍未命中组件文件：" + resolved);
            }
            patch.commit();
        }
    }

    static Patch merge(Object target, Object donor, File directory) throws Exception {
        Field elements = field(target.getClass(), "nativeLibraryPathElements");
        Field directories = field(target.getClass(), "nativeLibraryDirectories");
        Object previousElements = elements.get(target);
        Object additions = field(donor.getClass(), "nativeLibraryPathElements").get(donor);
        if (previousElements == null || additions == null || !previousElements.getClass().isArray()
                || previousElements.getClass() != additions.getClass() || Array.getLength(additions) == 0) {
            throw new IOException("ROM nativeLibraryPathElements 形状不兼容");
        }
        Object previousDirectories = directories.get(target);
        if (!(previousDirectories instanceof List)) throw new IOException("ROM nativeLibraryDirectories 不是 List");
        Object donatedDirectories = field(donor.getClass(), "nativeLibraryDirectories").get(donor);
        File canonical = directory.getCanonicalFile();
        if (!(donatedDirectories instanceof List) || ((List<?>) donatedDirectories).size() != 1
                || !canonical.equals(((File) ((List<?>) donatedDirectories).get(0)).getCanonicalFile())) {
            throw new IOException("临时 loader 的应用 native 搜索目录不唯一或与组件不一致");
        }
        List<File> nextDirectories = new ArrayList<>();
        for (Object value : (List<?>) previousDirectories) {
            if (!(value instanceof File)) throw new IOException("ROM native 目录含非 File 条目");
            nextDirectories.add((File) value);
        }
        if (!nextDirectories.contains(canonical)) nextDirectories.add(canonical);
        // The constructor searches its one explicit app directory first, followed by system
        // directories. Donate only that first element; never duplicate or reorder system paths.
        int oldLength = Array.getLength(previousElements);
        Object merged = Array.newInstance(previousElements.getClass().getComponentType(), oldLength + 1);
        System.arraycopy(previousElements, 0, merged, 0, oldLength);
        Array.set(merged, oldLength, Array.get(additions, 0));
        Patch patch = new Patch(target, elements, directories, previousElements, previousDirectories);
        try {
            directories.set(target, nextDirectories);
            elements.set(target, merged);
            return patch;
        } catch (Exception failure) {
            try { patch.close(); } catch (Exception rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { Field field = current.getDeclaredField(name); field.setAccessible(true); return field; }
            catch (NoSuchFieldException missing) { /* The pathList field belongs to BaseDexClassLoader. */ }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    static final class Patch implements AutoCloseable {
        private final Object target;
        private final Field elements, directories;
        private final Object previousElements, previousDirectories;
        private boolean committed;
        Patch(Object target, Field elements, Field directories, Object previousElements, Object previousDirectories) {
            this.target=target; this.elements=elements; this.directories=directories;
            this.previousElements=previousElements; this.previousDirectories=previousDirectories;
        }
        void commit() { committed=true; }
        @Override public void close() throws IllegalAccessException {
            if (!committed) { elements.set(target, previousElements); directories.set(target, previousDirectories); }
        }
    }
}
