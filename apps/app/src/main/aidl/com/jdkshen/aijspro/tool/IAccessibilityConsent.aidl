package com.jdkshen.aijspro.tool;

// The decision belongs to one live request, even across :script and Node processes.
interface IAccessibilityConsent {
    boolean pending();
    void respond(int decision);
}
