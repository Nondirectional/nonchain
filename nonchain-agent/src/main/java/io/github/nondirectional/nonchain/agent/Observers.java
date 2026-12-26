package io.github.nondirectional.nonchain.agent;

/** Isolate optional host observers without suppressing a JVM shutdown or resource failure. */
final class Observers {
    private Observers() {}

    @SuppressWarnings("removal")
    static void deliver(Runnable callback) {
        try {
            callback.run();
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable ignored) {
            // Never forward raw observer failures to a log, another subscriber or the model.
        }
    }
}
