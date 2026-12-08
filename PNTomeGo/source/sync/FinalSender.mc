import Toybox.Lang;
import Toybox.Communications;
import Toybox.Timer;

//! FinalSender — delivers the end-of-sync messages (final SYNC_STATUS, then STATS) to the phone
//! one at a time, and only then releases the system sync via notifySyncComplete.
//!
//! Why: the phone now waits for the watch's final SYNC_STATUS before it stops its HTTP server, so
//! that message must actually arrive. Connect IQ handles one outbound message at a time: a second
//! transmit issued while the first is in flight fails silently (see PingReply), and the sync
//! process may exit as soon as notifySyncComplete is called. So: send message N only from message
//! N-1's onComplete/onError, retry a failed send a few times, and call notifySyncComplete last.
//!
//! A watchdog per send covers the case where Connect IQ never calls back. The whole chain is
//! bounded (MAX_TRIES x WATCHDOG_MS per message) so the sync is always released. Never throws.
class FinalSender extends Communications.ConnectionListener {
    //! Attempts per message (first try + retries).
    private const MAX_TRIES = 3;
    //! How long to wait for onComplete/onError before treating the send as failed.
    private const WATCHDOG_MS = 5000;
    //! Pause before re-sending after onError.
    private const RETRY_DELAY_MS = 1000;

    private var _control as ControlChannel?;
    private var _messages as Array<Dictionary>;
    private var _error as String?;
    private var _index as Number = 0;
    private var _tries as Number = 0;
    private var _timer as Timer.Timer? = null;
    private var _done as Boolean = false;
    //! True while the timer is a retry delay (after onError) rather than a watchdog.
    private var _waitingRetry as Boolean = false;

    //! @param control the control channel (null → nothing is sent, the sync is released at once).
    //! @param messages the messages to deliver, in order.
    //! @param error the value for notifySyncComplete (null = success).
    function initialize(control as ControlChannel?, messages as Array<Dictionary>, error as String?) {
        ConnectionListener.initialize();
        _control = control;
        _messages = messages;
        _error = error;
    }

    function start() as Void {
        _index = 0;
        _tries = 0;
        sendCurrent();
    }

    private function sendCurrent() as Void {
        var control = _control;
        if (control == null || _index >= _messages.size()) {
            release();
            return;
        }
        _tries++;
        arm(WATCHDOG_MS);
        // ControlChannel.transmit never throws; a synchronous failure just leaves no callback,
        // which the watchdog handles.
        control.transmit(_messages[_index], null, self);
    }

    function onComplete() as Void {
        if (_done) {
            return;
        }
        DebugLog.log("FIN", "sent msg " + _index.toString() + " try " + _tries.toString());
        next();
    }

    function onError() as Void {
        if (_done) {
            return;
        }
        DebugLog.log("FIN", "send FAILED msg " + _index.toString() + " try " + _tries.toString());
        retryOrSkip(RETRY_DELAY_MS);
    }

    //! Watchdog / retry-delay timer.
    function onTimer() as Void {
        if (_done) {
            return;
        }
        if (_waitingRetry) {
            _waitingRetry = false;
            sendCurrent();
            return;
        }
        DebugLog.log("FIN", "no callback msg " + _index.toString() + " try " + _tries.toString());
        retryOrSkip(0);
    }

    private function retryOrSkip(delayMs as Number) as Void {
        if (_tries < MAX_TRIES) {
            if (delayMs > 0) {
                _waitingRetry = true;
                arm(delayMs);
            } else {
                sendCurrent();
            }
            return;
        }
        next();
    }

    private function next() as Void {
        disarm();
        _index++;
        _tries = 0;
        _waitingRetry = false;
        sendCurrent();
    }

    //! Release the system sync exactly once.
    private function release() as Void {
        if (_done) {
            return;
        }
        _done = true;
        disarm();
        try {
            Communications.notifySyncComplete(_error);
        } catch (ex) {
        }
    }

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
            // No timer: release now rather than risk hanging the sync.
            release();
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
}
