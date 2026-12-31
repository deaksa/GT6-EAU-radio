package app.h6radio;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Thin client for the vendor gateway, com.szchoiceway.eventcenter.IEventService.
 * The transaction numbers are the vendor's own (see the device-reveng project's
 * AIDL_ORDINALS.md). Calls are marshalled by hand, so only what we use is here.
 */
final class Gateway {
    static final String PACKAGE = "com.szchoiceway.eventcenter";
    static final String ACTION = "com.szchoiceway.eventcenter.EventService";
    private static final String TOKEN = "com.szchoiceway.eventcenter.IEventService";
    private static final String CALLBACK_TOKEN = "com.szchoiceway.eventcenter.ICallbackfn";

    static final int T_sendMode = 1;
    static final int T_sendRadioKey = 2;
    static final int T_sendUserFreq = 6;
    static final int T_sendSetup = 10;
    static final int T_getRadioFreq = 12;
    static final int T_getRadioFreqList = 13;
    static final int T_getRadioBand = 14;
    static final int T_getRadioNum = 15;
    static final int T_getRadioRDSState = 16;
    static final int T_getRadioPTYNum = 18;
    static final int T_getRadioPTYName = 19;
    static final int T_getRadioAFState = 20;
    static final int T_getRadioTAState = 21;
    static final int T_getRadioSteroIconState = 26;
    static final int T_getRadioTPIconState = 27;
    static final int T_getRadioTrafficState = 28;
    static final int T_setRadioCallback = 29;
    static final int T_setCurModeCallback = 30;
    static final int T_exitCurMode = 31;
    static final int T_getValidMode = 46;
    static final int T_setValidModeInfor = 62;
    static final int T_changeSetup = 78;
    static final int T_setValidModeAllInfor = 90;
    static final int T_getCanVer = 105;
    static final int T_postRunModeActivity = 121;

    static final int SRC_RADIO = 1;
    static final int SRC_CARPLAY = 32;
    static final int KEY_SEEK_DOWN = 16, KEY_SEEK_UP = 17, KEY_FM = 30, KEY_AM = 31;
    static final int KEY_AF = 21, KEY_GENRE_SEEK = 22, KEY_TA = 23;

    interface Events {
        void onEvent(int what, int arg1, int arg2, String text);
    }

    /** Server side of ICallbackfn: notifyEvt = 1, checkIsActive = 2. */
    static final class Callback extends Binder {
        private final Events events;

        Callback(Events events) {
            this.events = events;
            attachInterface(null, CALLBACK_TOKEN);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == 1) {
                data.enforceInterface(CALLBACK_TOKEN);
                int what = data.readInt();
                int arg1 = data.readInt();
                int arg2 = data.readInt();
                data.createByteArray();
                String text = data.readString();
                events.onEvent(what, arg1, arg2, text);
                if (reply != null) reply.writeNoException();
                return true;
            }
            if (code == 2) {
                data.enforceInterface(CALLBACK_TOKEN);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(0);
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    private final IBinder binder;

    Gateway(IBinder binder) {
        this.binder = binder;
    }

    private interface Reader<T> {
        T read(Parcel reply);
    }

    private <T> T call(int code, Object[] args, Reader<T> reader) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(TOKEN);
            for (Object a : args) {
                if (a instanceof Integer) data.writeInt((Integer) a);
                else if (a instanceof Byte) data.writeByte((Byte) a);
                else if (a instanceof Boolean) data.writeInt(((Boolean) a) ? 1 : 0);
                else if (a instanceof String) data.writeString((String) a);
                else if (a instanceof IBinder) data.writeStrongBinder((IBinder) a);
                else throw new IllegalArgumentException(String.valueOf(a));
            }
            if (!binder.transact(code, data, reply, 0)) {
                throw new RemoteException("gateway has no call " + code);
            }
            reply.readException();
            return reader == null ? null : reader.read(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static final Reader<Integer> INT = new Reader<Integer>() {
        @Override public Integer read(Parcel r) { return r.readInt(); }
    };
    private static final Reader<String> STRING = new Reader<String>() {
        @Override public String read(Parcel r) { return r.readString(); }
    };
    private static final Reader<int[]> INTS = new Reader<int[]>() {
        @Override public int[] read(Parcel r) { return r.createIntArray(); }
    };

    /** The vendor radio's own order: own the mode, take tuner events, then switch the amp over. */
    void claim(Callback cb) throws RemoteException {
        call(T_setCurModeCallback, new Object[]{SRC_RADIO, cb}, null);
        call(T_setRadioCallback, new Object[]{cb}, null);
        call(T_sendMode, new Object[]{SRC_RADIO, true}, null);
    }

    void release() throws RemoteException {
        call(T_exitCurMode, new Object[]{SRC_RADIO}, null);
    }

    void key(int key) throws RemoteException {
        call(T_sendRadioKey, new Object[]{key}, null);
    }

    void tune(int freq, boolean fm) throws RemoteException {
        call(T_sendUserFreq, new Object[]{freq, fm}, null);
    }

    void changeSetup(String key, String value) throws RemoteException {
        call(T_changeSetup, new Object[]{key, value}, null);
    }

    /**
     * The vendor players' now-playing message. Whether the car's own display uses it depends on
     * the car profile and the CAN box. Play status: 3 playing, 4 stopped.
     */
    void nowPlaying(String title, String detail, boolean playing) throws RemoteException {
        call(T_setValidModeInfor, new Object[]{title, detail, playing}, null);
        call(T_setValidModeAllInfor, new Object[]{title, "", detail, 0, 0, 0, 0, 0, 0, 0, 0, playing ? 3 : 4}, null);
    }
    String canVersion() throws RemoteException { return call(T_getCanVer, new Object[0], STRING); }

    /** What the Mode button does: open the app that belongs to a source. */
    void openSource(int mode) throws RemoteException {
        call(T_postRunModeActivity, new Object[]{mode}, null);
    }

    int freq() throws RemoteException { return call(T_getRadioFreq, new Object[0], INT); }
    int presetNumber() throws RemoteException { return call(T_getRadioNum, new Object[0], INT); }
    int band() throws RemoteException { return call(T_getRadioBand, new Object[0], INT); }
    int mode() throws RemoteException { return call(T_getValidMode, new Object[0], INT); }
    boolean stereo() throws RemoteException { return call(T_getRadioSteroIconState, new Object[0], INT) != 0; }
    boolean af() throws RemoteException { return call(T_getRadioAFState, new Object[0], INT) != 0; }
    boolean ta() throws RemoteException { return call(T_getRadioTAState, new Object[0], INT) != 0; }
    /** The station carries traffic news at all. */
    boolean tp() throws RemoteException { return call(T_getRadioTPIconState, new Object[0], INT) != 0; }
    /** A traffic announcement is on air now. */
    boolean traffic() throws RemoteException { return call(T_getRadioTrafficState, new Object[0], INT) != 0; }
    int genre() throws RemoteException { return call(T_getRadioPTYNum, new Object[0], INT); }
    void genreSeek(int genre) throws RemoteException {
        call(T_sendSetup, new Object[]{(byte) 3, (byte) genre}, null);
        key(KEY_GENRE_SEEK);
    }
    /** The vendor clears the genre when done with it, so an ordinary seek isn't filtered. */
    void clearGenre() throws RemoteException {
        call(T_sendSetup, new Object[]{(byte) 3, (byte) 0}, null);
    }
    boolean rds() throws RemoteException { return call(T_getRadioRDSState, new Object[0], INT) != 0; }
    /** Misnamed by the vendor: this is the RDS station name, not the programme type. */
    String stationName() throws RemoteException { return call(T_getRadioPTYName, new Object[0], STRING); }
    int[] stockPresets() throws RemoteException { return call(T_getRadioFreqList, new Object[0], INTS); }
}
