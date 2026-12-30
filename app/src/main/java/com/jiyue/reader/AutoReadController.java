package com.jiyue.reader;

import android.view.Choreographer;

/** One session owns at most one frame callback. Time spent paused never becomes scroll distance. */
final class AutoReadController implements Choreographer.FrameCallback {
    interface Target {
        int height();
        int speed();
        boolean advance(int pixels, float fraction);
    }

    private final Choreographer frames = Choreographer.getInstance();
    private final Target target;
    private boolean running;
    private long previous = -1;
    private double remainder;

    AutoReadController(Target target) {
        this.target = target;
    }

    static double secondsPerScreen(int speed) {
        return speed <= 50 ? 24 - (speed - 1) * 9.0 / 49 : 15 - (speed - 50) * 9.0 / 50;
    }

    void setRunning(boolean enabled) {
        if (running == enabled) return;
        running = enabled;
        previous = -1;
        if (running) frames.postFrameCallback(this);
        else frames.removeFrameCallback(this);
    }

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        int height = target.height();
        if (height <= 0) {
            setRunning(false);
            return;
        }
        if (previous >= 0) {
            long elapsed = Math.min(50_000_000L, Math.max(0, frameTimeNanos - previous));
            remainder += height * (elapsed / 1_000_000_000.0) / secondsPerScreen(target.speed());
            int pixels = (int) remainder;
            remainder -= pixels;
            if (!target.advance(pixels, (float) remainder)) {
                remainder = 0;
                setRunning(false);
                return;
            }
        }
        previous = frameTimeNanos;
        if (running) frames.postFrameCallback(this);
    }
}
