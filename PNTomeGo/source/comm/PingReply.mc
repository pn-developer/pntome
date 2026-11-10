import Toybox.Lang;
import Toybox.System;
import Toybox.Communications;

//! PingReply — answers the phone's PING ("Refresh stats") with PONG, then STATS, then the
//! audiobook BOOKMARKs and (debug builds) the pending LOG lines.
//!
//! Strictly ONE TRANSMIT IN FLIGHT, like BookmarkSender / DebugLog.LogSender: STATS goes out only
//! from the PONG's onComplete/onError, and the bookmark + log chains start only once STATS has
//! been handed off. Firing PONG and STATS back to back made the second transmit fail silently on
//! the device (the phone saw the PONG but never the STATS), because Connect IQ handles one
//! outbound message at a time.
//!
//! A failed PONG still moves on to STATS (best effort — the stats are what the phone shows).
//! A chain whose callbacks never arrive is stale after STALE_MS, so the next PING can start fresh.
//! Never throws; never logs the secret (Req 7.3, 8.5).
module PingReply {
    //! After this long an unfinished reply no longer blocks a new one.
    const STALE_MS = 30000;

    //! The running reply (null when idle); also keeps it referenced while transmits pend.
    var active as PingReplyChain? = null;

    //! Start replying to a PING. Returns false when a reply is already running.
    function start(control as ControlChannel, pairingId as String) as Boolean {
        try {
            var running = active;
            if (running != null && !running.isStale()) {
                DebugLog.log("ping", "reply already running, PING ignored");
                return false;
            }
            var chain = new PingReplyChain(control, pairingId);
            active = chain;
            chain.sendPong();
            return true;
        } catch (ex) {
            active = null;
            return false;
        }
    }

    //! Build the STATS message from the CURRENT persisted stats. A PING is not a sync, so nothing
    //! is recomputed: before the first sync this yields 0/0 and no lastSyncAt ("never", Req 5.4).
    function buildStats(pairingId as String) as Dictionary {
        var stats = StatsStore.load();
        return Messages.buildStats(pairingId, StatsStore.fileCountOf(stats),
            StatsStore.folderCountOf(stats), StatsStore.lastSyncAtOf(stats));
    }
}

//! One PING reply run (see PingReply). Steps: PONG -> STATS -> bookmarks + log lines.
class PingReplyChain extends Communications.ConnectionListener {
    private const STEP_PONG = 0;
    private const STEP_STATS = 1;
    private const STEP_DONE = 2;

    private var _control as ControlChannel;
    private var _pairingId as String;
    private var _step as Number;
    private var _startedAt as Number;

    function initialize(control as ControlChannel, pairingId as String) {
        ConnectionListener.initialize();
        _control = control;
        _pairingId = pairingId;
        _step = STEP_PONG;
        _startedAt = System.getTimer();
    }

    function isStale() as Boolean {
        return (System.getTimer() - _startedAt) > PingReply.STALE_MS;
    }

    //! Step 1: the liveness reply the phone is waiting on.
    function sendPong() as Void {
        _step = STEP_PONG;
        try {
            _control.transmit(Messages.buildPong(_pairingId), null, self);
        } catch (ex) {
            // ControlChannel.transmit already swallows failures; this is belt and braces.
            sendStats();
        }
    }

    function onComplete() as Void {
        advance(true);
    }

    function onError() as Void {
        advance(false);
    }

    private function advance(ok as Boolean) as Void {
        if (_step == STEP_PONG) {
            DebugLog.log("ping", "PONG " + (ok ? "sent" : "FAILED"));
            sendStats();
        } else if (_step == STEP_STATS) {
            DebugLog.log("ping", "STATS " + (ok ? "sent" : "FAILED"));
            finish();
        }
    }

    //! Step 2: current library stats (best effort even when the PONG failed).
    private function sendStats() as Void {
        _step = STEP_STATS;
        try {
            _control.transmit(PingReply.buildStats(_pairingId), null, self);
        } catch (ex) {
            DebugLog.log("ping", "STATS build FAILED " + DebugLog.describe(ex));
            finish();
        }
    }

    //! Step 3: hand over to the bookmark chain (one BOOKMARK per book, one in flight, PL-4.1)
    //! and the debug log forwarding (delayed by DebugLog.SEND_DELAY_MS). Both never throw.
    private function finish() as Void {
        if (_step == STEP_DONE) {
            return;
        }
        _step = STEP_DONE;
        if (PingReply.active == self) {
            PingReply.active = null;
        }
        BookmarkSender.sendAll(_control.method(:transmit), _pairingId);
        DebugLog.sendPending(_control, _pairingId);
    }
}
