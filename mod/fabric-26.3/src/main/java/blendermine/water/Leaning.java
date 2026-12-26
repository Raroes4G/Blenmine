package blendermine.water;

/** A boat, which leans with the waves. */
public interface Leaning {
    /** How far its mast goes along x and z for each block up. */
    double[] blendermine$lean(float partial);
}
