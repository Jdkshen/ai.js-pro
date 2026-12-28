package com.stardust.autojs.core.plugin;

import android.content.Intent;
import android.content.IntentSender;
import android.os.Bundle;
import android.os.UserHandle;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** SEC-04: no launch/start overload may reach the display-scoped base context unchecked. */
public class PluginDisplayContextLaunchTest {

    /** The context is only needed as a receiver: guarded methods must reject before using fields. */
    private static Object emptyInstance() throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
        return allocate.invoke(unsafe, PluginDisplayContext.class);
    }

    private static final class Denied {
        final String name;
        final Class<?>[] parameters;

        Denied(String name, Class<?>... parameters) {
            this.name = name;
            this.parameters = parameters;
        }

        @Override public String toString() {
            return name + Arrays.toString(parameters);
        }
    }

    private static final Denied[] DENIED = {
        new Denied("startActivityForResult", Intent.class, int.class),
        new Denied("startActivityForResult", Intent.class, int.class, Bundle.class),
        new Denied("startActivityForResult", String.class, Intent.class, int.class, Bundle.class),
        new Denied("startActivityAsUser", Intent.class, UserHandle.class),
        new Denied("startActivityAsUser", Intent.class, Bundle.class, UserHandle.class),
        new Denied("startActivitiesAsUser", Intent[].class, Bundle.class, UserHandle.class),
        new Denied("startServiceAsUser", Intent.class, UserHandle.class),
        new Denied("startForegroundServiceAsUser", Intent.class, UserHandle.class),
    };

    private static final Set<String> WHITELISTED = new HashSet<>(Arrays.asList(
        "startActivity", "startActivities", "startIntentSender",
        "startService", "startForegroundService", "bindService", "bindIsolatedService"));

    @Test public void everyDeclaredLaunchOverloadIsEitherWhitelistedOrDenied() {
        Set<String> seen = new HashSet<>();
        for (Method method : PluginDisplayContext.class.getDeclaredMethods()) {
            String name = method.getName();
            if (!name.startsWith("start") && !name.startsWith("bind")) continue;
            assertFalse("abstract launch entry " + method, Modifier.isAbstract(method.getModifiers()));
            seen.add(name);
            assertTrue("unreviewed Context launch entry: " + method,
                WHITELISTED.contains(name) || name.equals("startActivityForResult")
                    || name.equals("startActivityAsUser") || name.equals("startActivitiesAsUser")
                    || name.equals("startServiceAsUser") || name.equals("startForegroundServiceAsUser"));
        }
        for (Denied denied : DENIED) {
            assertTrue("missing denied overload " + denied, seen.contains(denied.name));
        }
    }

    @Test public void deniedOverloadsFailClosedBeforeReachingTheBaseContext() throws Exception {
        Object instance = emptyInstance();
        for (Denied denied : DENIED) {
            Method method = PluginDisplayContext.class.getDeclaredMethod(denied.name, denied.parameters);
            assertTrue("not public: " + method, Modifier.isPublic(method.getModifiers()));
            assertNotNull(method.getDeclaringClass());
            Object[] args = new Object[denied.parameters.length];
            for (int i = 0; i < args.length; i++) {
                Class<?> type = denied.parameters[i];
                args[i] = type == int.class ? Integer.valueOf(0) : null;
            }
            try {
                method.invoke(instance, args);
                fail("unblocked launch overload: " + denied);
            } catch (java.lang.reflect.InvocationTargetException thrown) {
                Throwable cause = thrown.getCause();
                assertTrue(denied + " threw " + cause, cause instanceof UnsupportedOperationException);
                assertTrue(denied + " must explain the whitelist: " + cause.getMessage(),
                    cause.getMessage() != null && cause.getMessage().contains("VD_PLUGIN_UI_UNSUPPORTED"));
            }
        }
    }

    @Test public void unsupportedKeepsTheDocumentedCode() {
        UnsupportedOperationException error = PluginDisplayContext.unsupported();
        assertTrue(error.getMessage().contains("VD_PLUGIN_UI_UNSUPPORTED"));
    }
}
