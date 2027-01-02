package io.github.fisummer.virtualdisplaysmoke;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Build;
import android.os.IBinder;
import android.view.Display;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public final class VirtualDisplayGroupSmokeTest {
    @Test
    public void trustedOwnDisplayGroupCanBeCreatedAndReleased() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;

        android.app.Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        instrumentation.getUiAutomation().adoptShellPermissionIdentity();

        ImageReader reader = null;
        VirtualDisplay display = null;
        try {
            Context context = instrumentation.getTargetContext();
            DisplayManager manager = context.getSystemService(DisplayManager.class);

            // Mika-compatible platform bit values; some VirtualDisplay flags are hidden.
            int flags = (1 << 0) | (1 << 3) | (1 << 6) | (1 << 7) | (1 << 8)
                    | (1 << 10) | (1 << 11) | (1 << 12) | (1 << 13) | (1 << 14) | (1 << 16);

            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 2);
            display = manager.createVirtualDisplay(
                    "dsh-cloud-smoke", 480, 800, 320, reader.getSurface(), flags);

            assertNotNull("createVirtualDisplay returned null", display);
            Display actual = display.getDisplay();
            assertTrue("Virtual display must not be the physical default display",
                    actual.getDisplayId() > Display.DEFAULT_DISPLAY);
            assertTrue("Virtual display must be valid", actual.isValid());
            assertNotNull("DisplayManager must resolve the new display ID",
                    manager.getDisplay(actual.getDisplayId()));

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
            if (display != null) display.release();
            if (reader != null) reader.close();
            instrumentation.getUiAutomation().dropShellPermissionIdentity();
        }
    }

    @Test
    public void targetAppKeepsRenderingWhenPhysicalDisplayTurnsOff() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;

        android.app.Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        instrumentation.getUiAutomation().adoptShellPermissionIdentity();

        ImageReader reader = null;
        VirtualDisplay display = null;
        final java.util.concurrent.atomic.AtomicInteger frames =
                new java.util.concurrent.atomic.AtomicInteger();
        final android.os.Handler frameHandler =
                new android.os.Handler(android.os.Looper.getMainLooper());
        boolean physicalDisplayTurnedOff = false;
        try {
            Context context = instrumentation.getTargetContext();
            DisplayManager manager = context.getSystemService(DisplayManager.class);
            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 3);
            reader.setOnImageAvailableListener(source -> {
                android.media.Image image = null;
                try {
                    image = source.acquireLatestImage();
                    if (image != null) frames.incrementAndGet();
                } finally {
                    if (image != null) image.close();
                }
            }, frameHandler);

            int flags = (1 << 0) | (1 << 3) | (1 << 6) | (1 << 7) | (1 << 8)
                    | (1 << 10) | (1 << 11) | (1 << 12) | (1 << 13) | (1 << 14) | (1 << 16);
            display = manager.createVirtualDisplay(
                    "dsh-render-off-smoke", 480, 800, 320, reader.getSurface(), flags);
            assertNotNull("VirtualDisplay creation failed", display);
            int displayId = display.getDisplay().getDisplayId();
            assertTrue("Expected non-default display", displayId > Display.DEFAULT_DISPLAY);

            SmokeTargetActivity.clickReceived = false;
            android.content.Intent intent = new android.content.Intent(context, SmokeTargetActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic()
                    .setLaunchDisplayId(displayId);
            context.startActivity(intent, options.toBundle());

            assertTrue("Target Activity did not render frames on VirtualDisplay",
                    waitForFrameIncrease(frames, 0, 8000L));
            int beforeOff = frames.get();

            instrumentation.getUiAutomation().executeShellCommand("input keyevent 26").close();
            long offDeadline = android.os.SystemClock.uptimeMillis() + 8000L;
            while (android.os.SystemClock.uptimeMillis() < offDeadline) {
                Display main = manager.getDisplay(Display.DEFAULT_DISPLAY);
                if (main != null && main.getState() == Display.STATE_OFF) {
                    physicalDisplayTurnedOff = true;
                    break;
                }
                android.os.SystemClock.sleep(100L);
            }
            assertTrue("Emulator physical display did not enter OFF state", physicalDisplayTurnedOff);

            assertTrue("VirtualDisplay stopped rendering after physical screen-off",
                    waitForFrameIncrease(frames, beforeOff, 5000L));

            // Verify input is routed to the still-running task display, not the physical display.
            instrumentation.getUiAutomation()
                    .executeShellCommand("input -d " + displayId + " tap 240 400").close();
            long clickDeadline = android.os.SystemClock.uptimeMillis() + 5000L;
            while (!SmokeTargetActivity.clickReceived
                    && android.os.SystemClock.uptimeMillis() < clickDeadline) {
                android.os.SystemClock.sleep(100L);
            }
            assertTrue("Target Activity did not receive a tap on the background display",
                    SmokeTargetActivity.clickReceived);
        } finally {
            if (physicalDisplayTurnedOff) {
                runCatchingShell(instrumentation, "input keyevent 26");
            }
            if (display != null) display.release();
            if (reader != null) reader.close();
            instrumentation.getUiAutomation().dropShellPermissionIdentity();
        }
    }

    private static boolean waitForFrameIncrease(
            java.util.concurrent.atomic.AtomicInteger frames, int baseline, long timeoutMs) {
        long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (frames.get() > baseline + 2) return true;
            android.os.SystemClock.sleep(100L);
        }
        return false;
    }

    private static void runCatchingShell(android.app.Instrumentation instrumentation, String command) {
        try {
            instrumentation.getUiAutomation().executeShellCommand(command).close();
        } catch (Exception ignored) {
            // Best-effort restore of the cloud emulator's physical display.
        }
    }
}
