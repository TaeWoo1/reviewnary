package com.sellerops.review.draft;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B368 — the review-reply claim check against a contrast set fixed BEFORE the rules were written
 * ({@code review/review-reply-claim-contrast.tsv}; T = tuning rows, H = held-out rows never tuned on).
 */
class ReviewReplyClaimCheckTest {

    record Row(String set, String id, String expect, String review, String evidence, String reply) {
    }

    static List<Row> rows() throws Exception {
        try (InputStream in = ReviewReplyClaimCheckTest.class.getResourceAsStream(
                "/review/review-reply-claim-contrast.tsv")) {
            List<Row> out = new ArrayList<>();
            String[] lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n");
            for (int i = 1; i < lines.length; i++) {
                String[] c = lines[i].split("\t", -1);
                out.add(new Row(c[0], c[1], c[2], c[3], c[4], c[5]));
            }
            return out;
        }
    }

    static String judge(Row r) {
        List<String> evidence = r.evidence().isBlank() ? List.of() : List.of(r.evidence());
        return ReviewReplyClaimCheck.unsupported(r.reply(), r.review(), evidence).isEmpty() ? "PASS" : "HOLD";
    }

    @Test
    void theTuningRowsAllAgree() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (Row r : rows()) {
            if (!java.util.Set.of("T", "R", "S", "M").contains(r.set())) {
                continue;
            }
            List<String> evidence = r.evidence().isBlank() ? List.of() : List.of(r.evidence());
            String got = judge(r);
            System.out.println("B368-T " + r.id() + " expect=" + r.expect() + " got=" + got + " "
                    + ReviewReplyClaimCheck.unsupported(r.reply(), r.review(), evidence));
            if (!got.equals(r.expect())) {
                wrong.add(r.id());
            }
        }
        assertThat(wrong).isEmpty();
    }

    /** The held-out rows: measured and written out, not asserted row by row (they were never tuned on). */
    @Test
    void theHeldOutRowsAreMeasured() throws Exception {
        List<String> lines = new ArrayList<>();
        int agree = 0;
        int total = 0;
        for (Row r : rows()) {
            if (!"H".equals(r.set())) {
                continue;
            }
            List<String> evidence = r.evidence().isBlank() ? List.of() : List.of(r.evidence());
            String got = judge(r);
            total++;
            if (got.equals(r.expect())) {
                agree++;
            }
            lines.add(r.id() + "|expect=" + r.expect() + "|got=" + got + "|"
                    + ReviewReplyClaimCheck.unsupported(r.reply(), r.review(), evidence));
        }
        lines.add("agree " + agree + "/" + total);
        Files.write(Path.of("build/review-claim-holdout.txt"), lines, StandardCharsets.UTF_8);
        assertThat(total).isEqualTo(24);
    }
}
