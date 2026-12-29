package vn.yourhrm.people.internal.domain.appraisal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The scoring rules of an appraisal form (BR-PPL-090/092): the overall score is
 * {@code goalWeight% x weighted goal score + competencyWeight% x weighted competency score}; every criterion is scored
 * {@code 0..scoreMax}; goal weights are % within the goal section (no weights = equal weights); the rating is the band
 * of the rating scale with the highest {@code minScore} not above the score. Scores are kept with 3 decimals, rounded
 * half up.
 */
public record AppraisalForm(BigDecimal goalWeight, BigDecimal competencyWeight, BigDecimal scoreMax,
        List<Competency> competencies, List<RatingBand> ratingScale) {

    public static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int SCALE = 3;

    public record Competency(String code, String name, BigDecimal weight) {
    }

    /** {@code guidePct}: share of the population the calibration guide expects in this band (optional). */
    public record RatingBand(String code, String name, BigDecimal minScore, BigDecimal guidePct) {
    }

    /** A goal to score: its weight within the goal section (null = equal share). */
    public record WeightedGoal(String goalId, BigDecimal weight) {
    }

    /** A deviation of the actual rating distribution from the guide (calibration warning, never a block). */
    public record Deviation(String ratingCode, int count, BigDecimal actualPct, BigDecimal guidePct) {
    }

    public AppraisalForm {
        competencies = competencies == null ? List.of() : List.copyOf(competencies);
        ratingScale = ratingScale == null ? List.of() : List.copyOf(ratingScale);
    }

    /** The configuration errors of the form (empty = valid); codes are stable problem codes. */
    public List<String> validate() {
        List<String> errors = new ArrayList<>();
        if (goalWeight == null || competencyWeight == null || goalWeight.signum() < 0 || competencyWeight.signum() < 0
                || goalWeight.add(competencyWeight).compareTo(HUNDRED) != 0) {
            errors.add("weights-must-total-100");
        }
        if (scoreMax == null || scoreMax.signum() <= 0) {
            errors.add("invalid-score-max");
        }
        if (competencyWeight != null && competencyWeight.signum() > 0) {
            if (competencies.isEmpty()) {
                errors.add("competencies-required");
            } else if (sum(competencies.stream().map(Competency::weight).toList()).compareTo(HUNDRED) != 0) {
                errors.add("competency-weights-must-total-100");
            }
        }
        Set<String> codes = new HashSet<>();
        for (Competency c : competencies) {
            if (c.code() == null || c.code().isBlank() || !codes.add(c.code())) {
                errors.add("duplicate-or-blank-competency-code");
            }
        }
        if (ratingScale.isEmpty()) {
            errors.add("rating-scale-required");
        } else {
            Set<String> bands = new HashSet<>();
            boolean zero = false;
            for (RatingBand b : ratingScale) {
                if (b.code() == null || b.code().isBlank() || !bands.add(b.code())) {
                    errors.add("duplicate-or-blank-rating-code");
                }
                if (b.minScore() == null || b.minScore().signum() < 0
                        || (scoreMax != null && b.minScore().compareTo(scoreMax) > 0)) {
                    errors.add("invalid-rating-min-score");
                } else if (b.minScore().signum() == 0) {
                    zero = true;
                }
            }
            if (!zero) {
                errors.add("rating-scale-must-start-at-0");
            }
            List<BigDecimal> guides = ratingScale.stream().map(RatingBand::guidePct).toList();
            if (guides.stream().anyMatch(g -> g != null) && (guides.stream().anyMatch(g -> g == null)
                    || sum(guides).compareTo(HUNDRED) != 0)) {
                errors.add("guide-pct-must-total-100");
            }
        }
        return errors.stream().distinct().toList();
    }

    /** Checks one criterion score; throws {@link IllegalArgumentException} outside {@code 0..scoreMax}. */
    public BigDecimal checkScore(BigDecimal score) {
        if (score == null || score.signum() < 0 || score.compareTo(scoreMax) > 0) {
            throw new IllegalArgumentException("A score lies in 0.." + scoreMax.stripTrailingZeros().toPlainString());
        }
        return score;
    }

    /**
     * The overall score of one review. Every goal and every competency must be scored when its section weighs
     * anything; extra keys are rejected.
     *
     * @throws IllegalArgumentException with a problem code as message prefix when a score is missing or invalid
     */
    public BigDecimal overall(List<WeightedGoal> goals, Map<String, BigDecimal> goalScores,
            Map<String, BigDecimal> competencyScores) {
        Map<String, BigDecimal> gs = goalScores == null ? Map.of() : goalScores;
        Map<String, BigDecimal> cs = competencyScores == null ? Map.of() : competencyScores;
        for (String k : gs.keySet()) {
            if (goals.stream().noneMatch(g -> g.goalId().equals(k))) {
                throw new IllegalArgumentException("unknown-goal: " + k);
            }
        }
        for (String k : cs.keySet()) {
            if (competencies.stream().noneMatch(c -> c.code().equals(k))) {
                throw new IllegalArgumentException("unknown-competency: " + k);
            }
        }
        BigDecimal total = BigDecimal.ZERO;
        if (goalWeight.signum() > 0) {
            if (goals.isEmpty()) {
                throw new IllegalArgumentException("goals-required: the form weighs goals; set goals first");
            }
            BigDecimal goalSection = weighted(goals.stream().map(g -> {
                BigDecimal s = gs.get(g.goalId());
                if (s == null) {
                    throw new IllegalArgumentException("score-missing: goal " + g.goalId());
                }
                return new BigDecimal[] {checkScore(s), g.weight()};
            }).toList());
            total = total.add(goalSection.multiply(goalWeight));
        }
        if (competencyWeight.signum() > 0) {
            BigDecimal compSection = weighted(competencies.stream().map(c -> {
                BigDecimal s = cs.get(c.code());
                if (s == null) {
                    throw new IllegalArgumentException("score-missing: competency " + c.code());
                }
                return new BigDecimal[] {checkScore(s), c.weight()};
            }).toList());
            total = total.add(compSection.multiply(competencyWeight));
        }
        return total.divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
    }

    /** The rating band of {@code score}. */
    public Optional<RatingBand> rating(BigDecimal score) {
        if (score == null) {
            return Optional.empty();
        }
        return ratingScale.stream().filter(b -> b.minScore().compareTo(score) <= 0)
                .max(Comparator.comparing(RatingBand::minScore));
    }

    public boolean hasRating(String code) {
        return ratingScale.stream().anyMatch(b -> b.code().equals(code));
    }

    /**
     * The rating distribution of {@code ratings} (one per appraisal) against the guide: bands whose share differs from
     * the guide by more than {@code tolerancePct} percentage points.
     */
    public List<Deviation> deviations(List<String> ratings, BigDecimal tolerancePct) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        ratingScale.forEach(b -> counts.put(b.code(), 0));
        ratings.stream().filter(counts::containsKey).forEach(r -> counts.merge(r, 1, Integer::sum));
        int n = ratings.size();
        List<Deviation> out = new ArrayList<>();
        for (RatingBand b : ratingScale) {
            if (b.guidePct() == null || n == 0) {
                continue;
            }
            int c = counts.get(b.code());
            BigDecimal pct = BigDecimal.valueOf(c).multiply(HUNDRED).divide(BigDecimal.valueOf(n), 2,
                    RoundingMode.HALF_UP);
            if (pct.subtract(b.guidePct()).abs().compareTo(tolerancePct) > 0) {
                out.add(new Deviation(b.code(), c, pct, b.guidePct()));
            }
        }
        return out;
    }

    /** Weighted average of {score, weight} pairs; null weights share equally. */
    private static BigDecimal weighted(List<BigDecimal[]> pairs) {
        boolean equal = pairs.stream().anyMatch(p -> p[1] == null);
        if (equal) {
            BigDecimal sum = pairs.stream().map(p -> p[0]).reduce(BigDecimal.ZERO, BigDecimal::add);
            return sum.divide(BigDecimal.valueOf(pairs.size()), 10, RoundingMode.HALF_UP);
        }
        BigDecimal weights = sum(pairs.stream().map(p -> p[1]).toList());
        if (weights.signum() == 0) {
            throw new IllegalArgumentException("goal-weights-invalid: the weights total 0");
        }
        BigDecimal sum = pairs.stream().map(p -> p[0].multiply(p[1])).reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(weights, 10, RoundingMode.HALF_UP);
    }

    static BigDecimal sum(List<BigDecimal> values) {
        return values.stream().map(v -> v == null ? BigDecimal.ZERO : v).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
