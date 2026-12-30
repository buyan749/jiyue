package com.jiyue.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AutoReadControllerTest {
    @Test public void legacySpeedsMigrateAndNewPreferenceTakesPrecedence() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
        prefs.edit().clear().apply();
        assertEquals(50, new ReadingSettings(context).speed);
        int[] expected = {1, 17, 34, 50, 67, 83, 100};
        for (int i = 0; i < expected.length; i++) {
            prefs.edit().putInt("speed", i).apply();
            assertEquals(expected[i], new ReadingSettings(context).speed);
        }
        new ReadingSettings(context).saveAutoSpeed(73);
        assertEquals(73, new ReadingSettings(context).speed);
        assertEquals(6, prefs.getInt("speed", -1));
    }

    @Test public void secondsPerScreenUseBothLinearSegments() {
        assertEquals(24, AutoReadController.secondsPerScreen(1), 0);
        assertEquals(15, AutoReadController.secondsPerScreen(50), 0);
        assertEquals(6, AutoReadController.secondsPerScreen(100), 0);
        assertEquals(24 - 9.0 * 24 / 49, AutoReadController.secondsPerScreen(25), .0001);
        assertEquals(10.5, AutoReadController.secondsPerScreen(75), .0001);
    }

    @Test public void framesCarrySubpixelDistanceAndIgnorePausedTime() {
        class Target implements AutoReadController.Target {
            int height = 240, distance;
            float fraction;
            public int height() { return height; }
            public int speed() { return 1; }
            public boolean advance(int pixels, float remainder) {
                distance += pixels;
                fraction = remainder;
                return true;
            }
        }
        Target target = new Target();
        AutoReadController controller = new AutoReadController(target);
        try {
            controller.setRunning(true);
            controller.doFrame(0);
            controller.doFrame(10_000_000L);
            assertEquals(0, target.distance);
            assertEquals(.1f, target.fraction, .0001f);
            controller.doFrame(1_000_000_000L);
            assertEquals(.6f, target.fraction, .0001f);
            controller.setRunning(false);
            controller.doFrame(2_000_000_000L);
            assertEquals(.6f, target.fraction, .0001f);
            controller.setRunning(true);
            controller.doFrame(3_000_000_000L);
            controller.doFrame(3_050_000_000L);
            assertEquals(1, target.distance);
            assertEquals(.1f, target.fraction, .0001f);
            target.height = 0;
            controller.doFrame(3_100_000_000L);
            target.height = 240;
            controller.doFrame(3_150_000_000L);
            assertEquals(.1f, target.fraction, .0001f);
        } finally {
            controller.setRunning(false);
        }
    }
}
