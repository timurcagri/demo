package qm.model;

/** Small deterministic generator (SplitMix64). The planner never uses any other source of randomness, so runs are repeatable. */
public final class Rng{
    private long state;

    public Rng(long seed){
        state = seed;
    }

    public long nextLong(){
        long z = (state += 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Uniform integer in [0, n). */
    public int nextInt(int n){
        return (int)Long.remainderUnsigned(nextLong(), n);
    }

    /** Uniform double in [0, 1). */
    public double next(){
        return (nextLong() >>> 11) * 0x1.0p-53;
    }

    public double range(double from, double to){
        return from + next() * (to - from);
    }

    public Rng split(){
        return new Rng(nextLong());
    }
}
