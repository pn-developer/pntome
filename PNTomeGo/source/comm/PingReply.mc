import Toybox.Lang;
import Toybox.System;
import Toybox.Communications;
import Toybox.Timer;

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
        var msg = Messages.buildStats(pairingId, StatsStore.fileCountOf(stats),
            StatsStore.folderCountOf(stats), StatsStore.lastSyncAtOf(stats));
        // Last-sync report (stored count, failures) so the phone can show what really happened.
        SyncReport.putInto(msg);
        return msg;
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
    private var _timer as Timer.Timer? = null;
    private var _statsSent as Boolean = false;
    private var _statsTries as Number = 0;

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
            arm(4000);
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

    //! Watchdog: Connect IQ sometimes never calls onComplete/onError (or a swallowed transmit
    //! failure leaves no callback), which used to stall the chain before STATS.
    private function arm(ms as Number) as Void {
        try {
            var t = _timer;
            if (t == null) {
                t = new Timer.Timer();
                _timer = t;
            }
            t.stop();
            t.start(method(:onTimer), ms, false);
        } catch (ex) {
        }
    }

    private function disarm() as Void {
        try {
            var t = _timer;
            if (t != null) {
                t.stop();
            }
        } catch (ex) {
        }
    }

    function onTimer() as Void {
        if (_step == STEP_PONG) {
            DebugLog.log("ping", "PONG no callback, sending STATS anyway");
            sendStats();
        } else if (_step == STEP_STATS) {
            if (!_statsSent && _statsTries < 4) {
                sendStats();
            } else {
                DebugLog.log("ping", "STATS no callback");
                finish();
            }
        }
    }

    private function advance(ok as Boolean) as Void {
        disarm();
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
        _statsTries += 1;
        _statsSent = false;
        try {
            // Direct call (not ControlChannel.transmit) so a synchronous failure is visible
            // here and can be retried instead of being swallowed.
            Communications.transmit(PingReply.buildStats(_pairingId) as Communications.TransmitType,
                null, self);
            _statsSent = true;
            arm(5000);
        } catch (ex) {
            DebugLog.log("ping", "STATS transmit FAILED " + DebugLog.describe(ex));
            arm(1000);
        }
    }

    //! Step 3: hand over to the bookmark chain (one BOOKMARK per book, one in flight, PL-4.1)
    //! and the debug log forwarding (delayed by DebugLog.SEND_DELAY_MS). Both never throw.
    private function finish() as Void {
        if (_step == STEP_DONE) {
            return;
        }
        _step = STEP_DONE;
        disarm();
        if (PingReply.active == self) {
            PingReply.active = null;
        }
        BookmarkSender.sendAll(_control.method(:transmit), _pairingId);
        DebugLog.sendPending(_control, _pairingId);
    }
}
