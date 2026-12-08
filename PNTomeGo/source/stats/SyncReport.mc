import Toybox.Lang;
import Toybox.Time;
import Toybox.Application;

//! SyncReport — the outcome of the LAST sync, kept on the watch and reported to the phone.
//!
//! The Downloader collects one entry per track that was not stored (failed or skipped) while it
//! runs, and saves the report when the sync ends (clean, error or cancelled). The report is added
//! to every STATS message (end of a clean sync, and every PING / "Refresh stats"), so the phone
//! gets it even when the sync process could not send anything at the end.
//!
//! Wire format: flat STATS fields only, numbers and strings, no arrays (an Array in a message
//! once crashed the phone's Connect IQ SDK, see DebugLog). The failure list is ONE string:
//!   "<id8>=<reason>;<id8>=<reason>;..."
//! where <id8> is the first 8 characters of the track id (a SHA-1 hex string; the phone matches
//! the prefix against its own track list) and <reason> is an HTTP status / Connect IQ error code
//! (e.g. "404", "-104") or a label: "nomedia", "storage", "setup", "exception", "unsupported".
//! At most MAX_ENTRIES entries are kept; FIELD_FAILED / FIELD_SKIPPED still carry the full counts.
//!
//! Never logs the pairing secret or server URL (Req 7.3). Never throws.
module SyncReport {
    //! Storage key for the saved report (a flat Dictionary in the STATS field shape below).
    const KEY = "syncReport";
    //! Max failure entries kept / sent (20 x ~14 chars keeps the string under ~300 chars).
    const MAX_ENTRIES = 20;
    //! Characters of the track id sent per entry.
    const ID_PREFIX_LEN = 8;

    //! STATS fields carrying the report (all optional on the wire).
    const FIELD_AT = "rptAt";           // Number: epoch seconds when the sync ended
    const FIELD_TOTAL = "rptTotal";     // Number: tracks the sync had to process
    const FIELD_STORED = "rptStored";   // Number: tracks downloaded and stored
    const FIELD_FAILED = "rptFailed";   // Number: tracks that failed
    const FIELD_SKIPPED = "rptSkipped"; // Number: tracks skipped (unsupported format)
    const FIELD_ERROR = "rptError";     // String: why the sync stopped early ("cancelled", ...)
    const FIELD_FAILS = "rptFails";     // String: "<id8>=<reason>;..." (see above)

    //! One list entry for track `id` with `reason`. Never throws.
    function entry(id as Object?, reason as String) as String {
        var prefix = "?";
        if (id instanceof String && !(id as String).equals("")) {
            var s = id as String;
            if (s.length() > ID_PREFIX_LEN) {
                var cut = s.substring(0, ID_PREFIX_LEN);
                s = (cut == null) ? s : cut;
            }
            prefix = s;
        }
        return prefix + "=" + reason;
    }

    //! Join entries into the wire string ("a=1;b=2"), keeping at most MAX_ENTRIES.
    function joinEntries(entries as Array<String>) as String {
        var out = "";
        var n = entries.size() < MAX_ENTRIES ? entries.size() : MAX_ENTRIES;
        for (var i = 0; i < n; i++) {
            if (i > 0) {
                out += ";";
            }
            out += entries[i];
        }
        return out;
    }

    //! Build the report dictionary (STATS field shape). `error` null = the sync ran to the end.
    function build(total as Number, stored as Number, failed as Number, skipped as Number,
            error as String?, entries as Array<String>) as Dictionary {
        var report = {
            FIELD_AT => Time.now().value(),
            FIELD_TOTAL => total,
            FIELD_STORED => stored,
            FIELD_FAILED => failed,
            FIELD_SKIPPED => skipped,
            FIELD_FAILS => joinEntries(entries)
        };
        if (error != null) {
            report.put(FIELD_ERROR, error);
        }
        return report;
    }

    //! Persist the report. Never throws (a full storage just loses the report).
    function save(report as Dictionary) as Void {
        try {
            Application.Storage.setValue(KEY, report as Application.Storage.ValueType);
        } catch (ex) {
        }
    }

    //! Saved report, or null before the first sync / when unreadable.
    function load() as Dictionary? {
        try {
            var raw = Application.Storage.getValue(KEY);
            return (raw instanceof Dictionary) ? (raw as Dictionary) : null;
        } catch (ex) {
            return null;
        }
    }

    //! Copy the saved report's fields into an outgoing STATS message (only fields of the expected
    //! type, so a corrupt stored value can't put an odd type on the wire). No-op without a report.
    function putInto(msg as Dictionary) as Void {
        var report = load();
        if (report == null) {
            return;
        }
        var numbers = [FIELD_AT, FIELD_TOTAL, FIELD_STORED, FIELD_FAILED, FIELD_SKIPPED];
        for (var i = 0; i < numbers.size(); i++) {
            var v = report.get(numbers[i]);
            if (v instanceof Number) {
                msg.put(numbers[i], v);
            }
        }
        var strings = [FIELD_ERROR, FIELD_FAILS];
        for (var i = 0; i < strings.size(); i++) {
            var v = report.get(strings[i]);
            if (v instanceof String) {
                msg.put(strings[i], v);
            }
        }
    }
}
