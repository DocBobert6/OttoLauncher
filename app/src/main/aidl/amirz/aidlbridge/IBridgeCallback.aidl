package amirz.aidlbridge;

// Callback half of the bridge wire protocol (see IBridge.aidl): the
// bridge reports the Google overlay service back to the launcher
// through this, wrapped so the launcher talks to Google through the
// debuggable bridge process.
interface IBridgeCallback {
    oneway void onServiceConnected(in ComponentName name, in IBinder service);

    oneway void onServiceDisconnected(in ComponentName name);
}
