package app.h6radio;

/**
 * What the car's power signals mean for the radio. The unit announces "contact off" and "going to
 * sleep" separately, may clear the open apps before, between or after them, and may skip the sleep on
 * a short stop. No Android in here, so test/CarPowerTest.java can play the orders through.
 */
final class CarPower {
    private boolean off;
    private boolean slept;
    private boolean cleared;    // our screen was closed on the way down
    private boolean closing;    // the screen was closed while the car was on: by the listener, or a shutdown starting
    private boolean carryOn;

    boolean isOff() { return off; }

    /** The process was restarted while the car was off. */
    void restore(boolean wasPlaying) {
        off = true;
        slept = true;
        carryOn = wasPlaying;
    }

    /** Contact off, or going to sleep. True for the first sign of it. */
    boolean off(boolean sleep, boolean playing) {
        if (sleep) slept = true;
        if (off) return false;
        off = true;
        carryOn = playing;
        if (closing) cleared = true;
        closing = false;
        return true;
    }

    /** Our screen was closed. True if the radio has to stay, to carry on later. */
    boolean screenClosed() {
        if (off && carryOn) { cleared = true; return true; }
        if (!off) closing = true;
        return false;
    }

    /** Opened or playing again, or closed for good. */
    void settled() { closing = false; }

    /** The listener stopped the radio, so don't bring it back. */
    void stopped() { carryOn = false; }

    /** What to do when the car is on again. */
    static final class Wake {
        final boolean carryOn;
        /** It was a real stop, not a dip of the contact while starting the engine: show the app too. */
        final boolean away;
        Wake(boolean carryOn, boolean away) { this.carryOn = carryOn; this.away = away; }
    }

    /** Contact on, or awake. Null if the car wasn't off, or this was already handled. */
    Wake on() {
        if (!off) return null;
        Wake w = new Wake(carryOn, slept || cleared);
        off = slept = cleared = closing = carryOn = false;
        return w;
    }
}
