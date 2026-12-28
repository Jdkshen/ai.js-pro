package org.aijsprobe.vdworker;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

// No display metadata. The SDK should reject binding before this service runs.
public final class LegacyService extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }
}
