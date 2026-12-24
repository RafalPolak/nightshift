package dev.nightshift.app.ops;

/** A request that is understood but not possible at the moment. The message says why and what to do instead. */
public class JobRefusedException extends RuntimeException {

    public JobRefusedException(String message) {
        super(message);
    }
}
