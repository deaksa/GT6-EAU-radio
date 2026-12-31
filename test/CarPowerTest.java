package app.h6radio;

public final class CarPowerTest {
    private static int count;

    private static void ok(boolean good, String what) {
        count++;
        if (!good) throw new AssertionError(what);
    }

    private static void wake(CarPower p, boolean carryOn, boolean away, String what) {
        CarPower.Wake w = p.on();
        ok(w != null && w.carryOn == carryOn && w.away == away, what);
        ok(p.on() == null, what + ": the second signal does nothing");
    }

    public static void main(String[] a) {
        CarPower p = new CarPower();
        ok(p.on() == null, "awake without having been off");

        ok(p.off(false, true) && !p.off(true, false), "only the first sign counts");
        wake(p, true, true, "contact, sleep");

        p.off(true, true);
        ok(p.screenClosed(), "stays when cleared after the signal");
        wake(p, true, true, "sleep, cleared");

        ok(!p.screenClosed(), "closed with the car on");
        p.off(false, true);
        wake(p, true, true, "cleared just before the contact");

        p.screenClosed();
        p.settled();
        p.off(false, false);
        wake(p, false, false, "closed by the listener long before");

        p.off(false, true);
        wake(p, true, false, "a dip while starting the engine doesn't bring up the screen");

        p.off(true, false);
        ok(!p.screenClosed(), "wasn't playing: may close");
        wake(p, false, true, "wasn't playing: stays quiet");

        p.off(false, true);
        p.stopped();
        ok(!p.screenClosed(), "paused after contact off: may close");
        wake(p, false, false, "paused after contact off");

        p.restore(true);
        wake(p, true, true, "process restarted during the sleep");
        System.out.println(count + " car power checks ok");
    }
}
