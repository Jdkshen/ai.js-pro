package com.jdkshen.aijspro.vd;

/** Lifetime of one sender-side frame during a synchronous Binder reply. */
final class VdFrameReply<T> {
    interface Release<T> { void release(T value); }

    private final ThreadLocal<Scope> current = new ThreadLocal<>();
    private final Release<T> release;

    VdFrameReply(Release<T> release) {
        this.release = release;
    }

    boolean active() { return current.get() != null; }

    /** Owner holds the initial reference. Each synchronous parcel write holds one more. */
    static final class Shared<P> {
        final P value;
        private final Release<P> dispose;
        private int references = 1;

        Shared(P value, Release<P> dispose) {
            this.value = value;
            this.dispose = dispose;
        }

        synchronized void retain() {
            if (references == 0) throw new IllegalStateException("retired frame");
            references++;
        }

        void release() {
            synchronized (this) {
                if (references == 0) throw new IllegalStateException("already released");
                if (--references != 0) return;
            }
            dispose.release(value);
        }
    }

    Scope begin() {
        Scope scope = new Scope(current.get());
        current.set(scope);
        return scope;
    }

    T track(T frame) {
        Scope scope = current.get();
        if (scope != null) scope.frame = frame;
        return frame;
    }

    final class Scope implements AutoCloseable {
        // Synchronous Binder calls can re-enter on the same thread.
        private final Scope outer;
        private T frame;

        private Scope(Scope outer) { this.outer = outer; }

        @Override public void close() {
            if (current.get() != this) return;
            if (outer == null) current.remove();
            else current.set(outer);
            if (frame != null) release.release(frame);
        }
    }
}
