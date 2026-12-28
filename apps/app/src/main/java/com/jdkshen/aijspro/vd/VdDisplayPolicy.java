package com.jdkshen.aijspro.vd;

/** Request a system-trusted display only with the creator's existing OS permission. */
final class VdDisplayPolicy {
    private VdDisplayPolicy() {}

    interface Factory<T> {
        T create(int flags);
    }

    static int focusFlags(int ownFocus, int noSteal) {
        // Own focus alone does not prevent the virtual display from taking top focus.
        return ownFocus != 0 && noSteal != 0 ? ownFocus | noSteal : 0;
    }

    static <T> T create(int flags, int trusted, int focus, Factory<T> factory) {
        if (trusted != 0) {
            if (focus != 0) {
                T isolated = attempt(flags | trusted | focus, factory);
                if (isolated != null) return isolated;
            }
            T standard = attempt(flags | trusted, factory);
            if (standard != null) return standard;
        }
        return factory.create(flags);
    }

    private static <T> T attempt(int flags, Factory<T> factory) {
        try {
            return factory.create(flags);
        } catch (SecurityException | IllegalArgumentException denied) {
            // Changing optional flags cannot change the service's package/UID.
            if (VdDisplayIdentity.mismatch(denied)) throw denied;
            // Some vendors expose optional flags but reject them at creation.
            return null;
        }
    }
}
