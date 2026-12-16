package com.stardust.autojs.core.ui.inflater;

import com.stardust.autojs.core.ui.inflater.util.Drawables;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class ScriptViewLoaderTest {
    private static final String GALLERY = "test.gallery.GalleryView";
    private static final String OTHER = "test.gallery.Other";

    /** Different loaders define the same names, just as separate scripts can ship different DEX files. */
    private static final class GalleryLoader extends ClassLoader {
        GalleryLoader() {
            super(ScriptViewLoaderTest.class.getClassLoader());
        }

        @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!GALLERY.equals(name) && !OTHER.equals(name)) throw new ClassNotFoundException(name);
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null,
                    GALLERY.equals(name) ? "android/view/View" : "java/lang/Object", null);
            writer.visitEnd();
            byte[] code = writer.toByteArray();
            return defineClass(name, code, 0, code.length);
        }
    }

    // JVM Android stubs cannot construct Views. Test the lookup stage before invoking constructors.
    private static DynamicLayoutInflater inflater() {
        return new DynamicLayoutInflater(new ResourceParser(new Drawables())) {
            @Override protected void registerViewAttrSetters() {}
        };
    }

    private static Class<?> lookup(DynamicLayoutInflater inflater, String name) throws Exception {
        Method m = DynamicLayoutInflater.class.getDeclaredMethod("loadViewClass", String.class);
        m.setAccessible(true);
        try {
            return (Class<?>) m.invoke(inflater, name);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof ClassNotFoundException)
                throw (ClassNotFoundException) failure.getCause();
            throw failure;
        }
    }

    private static void missing(DynamicLayoutInflater inflater, String name) throws Exception {
        try {
            lookup(inflater, name);
            fail("Unexpected class " + name);
        } catch (ClassNotFoundException expected) {
            // Only a View defined by the explicit script loader is eligible.
        }
    }

    @Test public void loadedViewsAreScopedAndProjectCodeKeepsPriority() throws Exception {
        DynamicLayoutInflater page = inflater();
        DynamicLayoutInflater clone = new DynamicLayoutInflater(page);
        GalleryLoader script = new GalleryLoader();
        GalleryLoader project = new GalleryLoader();
        missing(page, GALLERY);
        page.addScriptClassLoader(script);
        assertSame(script.loadClass(GALLERY), lookup(page, GALLERY));
        assertSame(script.loadClass(GALLERY), lookup(clone, GALLERY));
        missing(page, OTHER);
        missing(inflater(), GALLERY);
        DynamicLayoutInflater unrelated = inflater();
        unrelated.addScriptClassLoader(new ClassLoader(script) {});
        missing(unrelated, GALLERY);
        page.setClassLoader(project);
        assertSame(project.loadClass(GALLERY), lookup(page, GALLERY));
        assertSame(script.loadClass(GALLERY), lookup(clone, GALLERY));
    }

    @Test public void companionDelegatesToTheSameLoaderFromRhino() {
        ImageLoader original = Drawables.getDefaultImageLoader();
        AtomicInteger calls = new AtomicInteger();
        ImageLoader stub = (ImageLoader) Proxy.newProxyInstance(ImageLoader.class.getClassLoader(),
                new Class<?>[]{ImageLoader.class}, (proxy, method, args) -> {
                    if (method.getName().equals("loadInto")) calls.incrementAndGet();
                    return null;
                });
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            Drawables.setDefaultImageLoader(stub);
            assertSame(stub, Drawables.Companion.getDefaultImageLoader());
            Scriptable scope = cx.initStandardObjects();
            cx.evaluateString(scope,
                    "var Drawables = Packages.com.stardust.autojs.core.ui.inflater.util.Drawables;" +
                    "Drawables.Companion.getDefaultImageLoader().loadInto(null, null);",
                    "gallery-callback", 1, null);
            assertEquals(1, calls.get());
        } finally {
            Drawables.Companion.setDefaultImageLoader(original);
            Context.exit();
        }
        assertSame(original, Drawables.getDefaultImageLoader());
    }
}
