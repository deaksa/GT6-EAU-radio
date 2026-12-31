package app.h6radio;
import org.json.*;
public class StationsTest {
    static int bad = 0;
    static void eq(Object got, Object want, String what) {
        boolean ok = String.valueOf(got).equals(String.valueOf(want)); if (!ok) bad++;
        System.out.println((ok ? "ok   " : "FAIL ") + what + (ok ? "" : ": " + got + " != " + want));
    }
    public static void main(String[] a) throws Exception {
        eq(CarText.hex(CarText.station(0, 3, CarText.frequency(10390, true))), "0D 08 5A A5 0D 91 01 30 34 00 00 00 00 00 31 30 33 2E 39 FD", "the car's own frequency message");
        eq(CarText.hex(CarText.station(0, 3, "ROCK FM")).substring(12), "0D 91 01 30 34 00 00 00 52 4F 43 4B 20 46 4D E4", "name in place of the frequency");
        eq(CarText.station(0, -5, "A MUCH TOO LONG NAME").length, 20, "long names are cut");
        eq(CarText.hex(CarText.title("ROCK")).substring(0, 41), "0D 08 5A A5 20 92 52 00 4F 00 43 00 4B 00", "name as a title");
        JSONArray l = new JSONArray("[{id:a,name:Kossuth,freq:10040,band:FM,rds:KOSSUTH},{id:b,name:Retro,freq:10330,band:FM},{id:c,name:X,freq:540,band:AM}]");
        eq(Stations.current(l, 10040, true, ""), 0, "by frequency");
        eq(Stations.current(l, 8990, true, "Kossuth "), 0, "by name");
        eq(Stations.current(l, 8990, true, "OTHER"), -1, "unknown");
        eq(Stations.current(l, 540, false, "KOSSUTH"), 2, "AM ignores names");
        eq(Stations.current(l, 10330, true, "KOSSUTH"), 1, "unlearned preset keeps its frequency");
        eq(Stations.learn(l, 10330, "RETRO"), 1, "learns a name");
        eq(Stations.learn(l, 10330, "HIRDETES"), -1, "scrolling text doesn't replace it");
        eq(Stations.current(l, 10330, true, "KOSSUTH"), 0, "same frequency, other station in another region");
        eq(Stations.learn(l, 8990, "KOSSUTH"), 0, "learns a frequency");
        eq(Stations.learn(l, 8990, "KOSSUTH"), -1, "only once");
        eq(Stations.learn(l, 9000, "NEW"), -1, "never adds stations by itself");
        eq(java.util.Arrays.toString(Stations.frequencies(l.getJSONObject(0), 8990)), "[8990, 10040]", "last heard first");
        eq(java.util.Arrays.toString(Stations.frequencies(l.getJSONObject(0), 9999)), "[10040, 8990]", "forgotten frequency ignored");
        eq(Stations.likeness("PETOFI", "Petőfi Rádió") > 0, true, "accents don't matter");
        eq(Stations.likeness("SLAGER", "Sláger FM") > Stations.likeness("SLAGER", "Az új sláger"), true, "best match first");
        eq(Stations.likeness("RADIO 1", "Kossuth Rádió"), 0, "common words don't match alone");
        eq(Stations.confidence("", "RETRO", "Retro Rádió") > Stations.confidence("", "RETRO", "Retro Disco Budapest"), true, "station beats a longer name");
        eq(Stations.confidence("", "RADIO 1", "Rádió 1"), 100, "Rádió 1 exact");
        eq(Stations.confidence("", "RADIO 1", "Rádió 1 Győr"), 80, "local version second");
        eq(Stations.confidence("", "RADIO 1", "Petőfi Rádió"), 0, "Radio 1 isn't just any radio");
        eq(Stations.confidence("", "KOSSUTH", "MR1 - Kossuth Rádió"), 60, "prefix in the directory");
        eq(Stations.confidence("", "ROCK", "Best Hard Rock Station"), 0, "short word inside others is no match");
        eq(Stations.confidence("Klub", "", "Klubrádió"), 95, "joined radio");
        eq(Stations.confidence("", "", "Rádió 1"), 0, "no name, no logo");
        eq(Stations.confidence("Rádió", "", "Kossuth Rádió"), 0, "only a common word");
        System.out.println(bad == 0 ? "ALL PASSED" : "FAILED " + bad); System.exit(bad == 0 ? 0 : 1);
    }
}
