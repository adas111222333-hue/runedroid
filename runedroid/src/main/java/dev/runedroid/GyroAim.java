package dev.runedroid;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.Surface;
import android.widget.Toast;

import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.input.InputStub;

/**
 * Gyro aiming with a controller: turning the phone (or a controller with a gyroscope, where
 * Android lets apps read it) moves the cursor, like moving a mouse. Your own movement, 1:1;
 * nothing moves by itself. Either while a button is held (let go to re-center your hands, no
 * drift) or always while a controller is in use.
 */
final class GyroAim implements SensorEventListener {
    static final String OFF = "off", HOLD = "hold", ALWAYS = "always";

    private final MainActivity a;
    private final Settings s;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SensorManager sm;
    private Sensor sensor;
    private boolean fromController, listening, held;
    private long lastTs;
    private float carryX, carryY;
    private static boolean toldNoGyro;

    GyroAim(MainActivity a, Settings s) {
        this.a = a;
        this.s = s;
    }

    /** The hold-to-aim button went down / up. */
    void hold(boolean down, InputDevice from) {
        held = down;
        if (down && !listening) start(from);
        else if (!down && !ALWAYS.equals(s.gyroMode())) stop();
    }

    /** A controller is in use: "always" starts listening. */
    void padActive(InputDevice from) {
        if (!listening && ALWAYS.equals(s.gyroMode())) start(from);
    }

    void stop() {
        held = false;
        if (listening && sm != null) sm.unregisterListener(this);
        listening = false;
        sensor = null;
        carryX = carryY = 0;
    }

    private void start(InputDevice from) {
        sensor = null;
        // A controller's own gyroscope (Android 12+, e.g. PlayStation controllers) is the one
        // you're moving; otherwise the phone's (in a clip-on controller you move the phone).
        if (android.os.Build.VERSION.SDK_INT >= 31 && from != null) {
            SensorManager csm = from.getSensorManager();
            Sensor g = csm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            if (g != null) {
                sm = csm;
                sensor = g;
                fromController = true;
            }
        }
        if (sensor == null) {
            sm = (SensorManager) a.getSystemService(Context.SENSOR_SERVICE);
            sensor = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            fromController = false;
        }
        if (sensor == null) {
            if (!toldNoGyro) {
                toldNoGyro = true;
                Toast.makeText(a, R.string.rd_gyro_none, Toast.LENGTH_LONG).show();
            }
            return;
        }
        lastTs = 0;
        carryX = carryY = 0;
        listening = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, ui);
    }

    private boolean active() {
        String mode = s.gyroMode();
        return ALWAYS.equals(mode) || (HOLD.equals(mode) && held);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float dt = lastTs == 0 ? 0 : (e.timestamp - lastTs) / 1e9f;
        lastTs = e.timestamp;
        if (!active() || ControlOverlay.afk || dt <= 0 || dt > 0.1f) return; // AFK screen: the phone moving isn't aiming
        float wx = e.values[0], wy = e.values[1], wz = e.values[2];
        // Turning around the screen's up axis moves the cursor sideways, tilting around its
        // left-right axis moves it up and down (like pointing the back of the phone).
        float aboutUp, aboutRight;
        if (fromController) { // held flat: its face points up
            aboutUp = wz;
            aboutRight = wx;
        } else {
            switch (a.getWindowManager().getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90: aboutUp = -wx; aboutRight = wy; break;
                case Surface.ROTATION_180: aboutUp = -wy; aboutRight = -wx; break;
                case Surface.ROTATION_270: aboutUp = wx; aboutRight = -wy; break;
                default: aboutUp = wy; aboutRight = wx; break;
            }
        }
        aboutUp = quiet(aboutUp);
        aboutRight = quiet(aboutRight);
        if (aboutUp == 0 && aboutRight == 0) return;
        // At 100%, turning about 30° moves the cursor across roughly half a tablet screen.
        float k = 1200 * a.getResources().getDisplayMetrics().density * s.gyroSpeed() / 100f
                * Gamepad.xPixelsPerScreenPixel(s);
        float dx = -aboutUp * dt * k + carryX, dy = -aboutRight * dt * k + carryY;
        int mx = (int) dx, my = (int) dy;
        carryX = dx - mx;
        carryY = dy - my;
        LorieView lv = a.getLorieView();
        if (lv != null && (mx != 0 || my != 0)) lv.sendMouseEvent(mx, my, InputStub.BUTTON_UNDEFINED, false, true);
    }

    /** Takes out the sensor's own tiny noise, so a still hand keeps the cursor still. */
    private static float quiet(float w) {
        float noise = 0.015f; // rad/s
        return Math.abs(w) <= noise ? 0 : w - Math.signum(w) * noise;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
