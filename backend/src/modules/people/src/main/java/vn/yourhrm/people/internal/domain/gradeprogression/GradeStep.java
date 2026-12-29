package vn.yourhrm.people.internal.domain.gradeprogression;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Dev1 ppl-p2, BR-PPL-042: periodic grade step (nâng bậc định kỳ). An employee becomes eligible for the next step when
 * they have held their grade, without interruption, for the rule's interval plus every extension (kéo dài thời hạn
 * nâng bậc, e.g. after a disciplinary sanction) recorded since they reached the grade.
 */
public final class GradeStep {

    private GradeStep() {
    }

    /** One PRIMARY assignment version ({@code validTo} exclusive, null = open). */
    public record Version(LocalDate validFrom, LocalDate validTo, UUID gradeId) {

        boolean covers(LocalDate d) {
            return !validFrom.isAfter(d) && (validTo == null || validTo.isAfter(d));
        }
    }

    /**
     * Start of the uninterrupted holding of the grade held on {@code asOf}: the earliest version of a contiguous run
     * of versions with that grade. Null when no version covers {@code asOf} or it has no grade.
     */
    public static LocalDate gradeStart(List<Version> versions, LocalDate asOf) {
        List<Version> desc = versions.stream().sorted(Comparator.comparing(Version::validFrom).reversed()).toList();
        int i = 0;
        while (i < desc.size() && !desc.get(i).covers(asOf)) {
            i++;
        }
        if (i == desc.size() || desc.get(i).gradeId() == null) {
            return null;
        }
        UUID grade = desc.get(i).gradeId();
        LocalDate start = desc.get(i).validFrom();
        for (int j = i + 1; j < desc.size(); j++) {
            Version older = desc.get(j);
            if (!Objects.equals(older.gradeId(), grade) || !start.equals(older.validTo())) {
                break;
            }
            start = older.validFrom();
        }
        return start;
    }

    /** The date of eligibility for the next step. */
    public static LocalDate eligibleOn(LocalDate gradeStart, int intervalMonths, int extensionMonths) {
        return gradeStart.plusMonths((long) intervalMonths + extensionMonths);
    }
}
