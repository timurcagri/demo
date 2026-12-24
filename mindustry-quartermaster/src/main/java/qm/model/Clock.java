package qm.model;

/**
 * Time from the point of view of one search. The second kind of clock only moves when work is reported to it, so that the results
 * of a search do not depend on the speed of the machine and can be repeated exactly.
 */
public final class Clock{
    private final boolean real;
    private long passed;

    public Clock(boolean real){
        this.real = real;
    }

    /** Nanoseconds since an arbitrary point in time. */
    public long now(){
        return real ? System.nanoTime() : passed;
    }

    /** Accounts for work that takes about this many nanoseconds on an ordinary machine. */
    public void spend(long nanos){
        passed += nanos;
    }
}
