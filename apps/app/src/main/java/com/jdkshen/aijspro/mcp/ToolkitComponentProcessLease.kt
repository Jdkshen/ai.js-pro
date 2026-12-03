package com.jdkshen.aijspro.mcp

import java.util.concurrent.atomic.AtomicBoolean

/** A stop request is asynchronous: only waitFor returning proves the process released its files. */
internal class ToolkitComponentProcessLease(private val lease:AutoCloseable) {
    private val attached=AtomicBoolean()

    fun attach(process:Process, afterExit:()->Unit={}) {
        check(attached.compareAndSet(false,true)){"组件租约已移交进程"}
        Thread({
            // A cancellation interrupts the job worker, never this independently owned reaper.
            while(true) {
                try { process.waitFor();break } catch(_:InterruptedException) { }
            }
            try { runCatching{afterExit()} } finally { runCatching{lease.close()} }
        },"component-process-exit").apply{isDaemon=true;start()}
    }

    /** A launch that never created a process has nothing left that could hold component files. */
    fun closeIfUnattached() { if(!attached.get())lease.close() }
}
