package io.github.fisummer.virtualdisplaysmoke;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Build;
import android.os.IBinder;
import android.view.Display;
import android.test.InstrumentationTestCase;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class VirtualDisplayGroupSmokeTest extends InstrumentationTestCase {
    public void testTrustedOwnDisplayGroupCanBeCreatedAndReleased() throws Exception {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }

        Instrumentation instrumentation = getInstrumentation();
        instrumentation.getUiAutomation().adoptShellPermissionIdentity();

        ImageReader reader = null;
        VirtualDisplay display = null;
        try {
            Context context = instrumentation.getTargetContext();
            DisplayManager manager = context.getSystemService(DisplayManager.class);

            int flags = flag("PUBLIC")
                    | flag("OWN_CONTENT_ONLY")
                    | flag("SUPPORTS_TOUCH")
                    | flag("TRUSTED")
                    | flag("OWN_FOCUS")
                    | flag("STEAL_TOP_FOCUS_DISABLED")
                    | flag("OWN_DISPLAY_GROUP")
                    | flag("ALWAYS_UNLOCKED");

            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 2);
            display = manager.createVirtualDisplay(
                    "dsh-cloud-smoke",
                    480,
                    800,
                    320,
                    reader.getSurface(),
                    flags
            );

            assertNotNull("createVirtualDisplay returned null", display);
            Display actual = display.getDisplay();
            assertTrue("Virtual display must not be the physical default display",
                    actual.getDisplayId() > Display.DEFAULT_DISPLAY);
            assertTrue("Virtual display must be valid", actual.isValid());
            assertNotNull("DisplayManager must resolve the new display ID",
                    manager.getDisplay(actual.getDisplayId()));

            // Record whether this Android image exposes per-display wake. Do not wake a display
            // during the smoke test; this is capability discovery only.
            boolean perDisplayWake = false;
            try {
                Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
                IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class).invoke(null, "power");
                Object power = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
                for (Method method : power.getClass().getMethods()) {
                    if (method.getName().equals("wakeUpWithDisplayId")
                            && method.getParameterTypes().length == 5) {
                        perDisplayWake = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
                // Hidden API visibility differs by emulator image; report unavailable.
            }

            android.os.Bundle status = new android.os.Bundle();
            status.putInt("virtual_display_id", actual.getDisplayId());
            status.putInt("android_api", Build.VERSION.SDK_INT);
            status.putBoolean("wake_up_with_display_id_available", perDisplayWake);
            instrumentation.sendStatus(0, status);
        } finally {
            if (display != null) {
                display.release();
            }
            if (reader != null) {
                reader.close();
            }
            instrumentation.getUiAutomation().dropShellPermissionIdentity();
        }
    }

    private static int flag(String name) throws Exception {
        Field field = DisplayManager.class.getDeclaredField("VIRTUAL_DISPLAY_FLAG_" + name);
        field.setAccessible(true);
        return field.getInt(null);
    }
}
