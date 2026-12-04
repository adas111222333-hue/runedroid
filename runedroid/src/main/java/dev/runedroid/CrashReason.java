package dev.runedroid;

/** Reads the end of the session log after RuneLite closed by itself and says why, in plain words. */
final class CrashReason {
    private CrashReason() {}

    /** A string resource with what happened and what to try. */
    static int explain(String log) {
        if (log == null) return R.string.rd_closed_text;
        if (log.contains("OutOfMemoryError")) return R.string.rd_closed_oom;
        boolean jvmCrash = log.contains("A fatal error has been detected by the Java Runtime")
                || log.contains("jvm_crash_pid") || log.contains("# SIGSEGV") || log.contains("# SIGBUS");
        if (jvmCrash)
            return log.contains("No Zink setup worked") ? R.string.rd_closed_gpu : R.string.rd_closed_jvm;
        if (log.contains("terminated with signal 9") || log.contains("(exit code 137)"))
            return R.string.rd_closed_killed;
        return R.string.rd_closed_text;
    }
}
