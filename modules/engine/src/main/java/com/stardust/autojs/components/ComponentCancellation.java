package com.stardust.autojs.components;

/** Cooperative cancellation before component publication. Never clears the interrupt flag. */
final class ComponentCancellation {
    private ComponentCancellation() { }
    static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ComponentException("COMPONENT_CANCELLED", "组件操作已取消，未激活本次安装");
        }
    }
}
