package org.possibilisticel.target;

/** Converts the model's probability of answering Yes into a necessity score */
public final class PossibilityTransform {
    private PossibilityTransform() {
    }

    public static double necessity(double probabilityYes, double n) {
        if (!Double.isFinite(probabilityYes) || probabilityYes < 0.0 || probabilityYes > 1.0) {
            throw new IllegalArgumentException("p_yes must be in [0, 1], got " + probabilityYes);
        }
        if (!Double.isFinite(n) || n <= 0.0) {
            throw new IllegalArgumentException("n must be positive and finite, got " + n);
        }

        if (probabilityYes <= 0.5) {
            return 0.0;
        }
        if (n == 1.0) {
            // for n = 1 this simpler formula gives exact results at all three cutoffs
            // p_yes = 0.625, 0.75 and 0.875 give scores of 0.25, 0.5 and 0.75
            return 2.0 * probabilityYes - 1.0;
        }
        if (probabilityYes == 1.0) {
            return 1.0;
        }

        // N = p_yes * (1 - (p_no / p_yes)^n). Use expm1 to avoid losing precision near a tie
        double logOdds = Math.log1p((2.0 * probabilityYes - 1.0) / (1.0 - probabilityYes));
        return -probabilityYes * Math.expm1(-n * logOdds);
    }
}
