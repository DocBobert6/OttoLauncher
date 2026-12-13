package amirz.aidlbridge;

import amirz.aidlbridge.IBridgeCallback;

// Wire protocol for the feed bridge (see otto-feed/README.md).
//
// This interface must keep exactly this package, name and method shape:
// it is the descriptor the launcher and the bridge agree on when the
// launcher asks the bridge to connect it to the Google app's overlay
// service. It is the same wire interface the generic AIDLBridge APK
// exposes, which is what lets Otto prove its own -1 page against
// AIDLBridge first (the staged proof) and then swap in Otto Feed
// without changing the Otto side at all.
//
// It is an interface declaration, not implementation: the bridge logic
// behind it (OttoBridge) is Otto's own code, written from scratch.
interface IBridge {
    oneway void bindService(in IBridgeCallback cb, in int flags);
}
