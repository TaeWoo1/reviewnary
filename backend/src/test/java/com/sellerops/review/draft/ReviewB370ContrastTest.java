package com.sellerops.review.draft;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B370 — complaint coverage for function failure, excessive heat, negation scope, double negation, prior expectations and
 * the boundary between a praised clause and a complaint clause. {@code review-coverage-dev-b370.tsv} was fixed before the
 * rules and was used to write them; {@code review-coverage-holdout-b370.tsv} was written by a separate agent from the spec
 * alone, sealed by hash, and is only MEASURED here. Counts go to {@code build/review-b370.txt}.
 *
 * <p>Per set: miss (a complaint the reply skipped, read as answered), over (an answered or complaint-free review marked),
 * recognition (a real complaint found / a complaint-free review read as one) and allowance (a reply that names the
 * complaint, accepted).
 */
class ReviewB370ContrastTest {

    static List<String[]> table(String name) throws Exception {
        try (InputStream in = ReviewB370ContrastTest.class.getResourceAsStream("/review/" + name)) {
            if (in == null) {
                return null;
            }
            String[] lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n");
            List<String[]> out = new ArrayList<>();
            for (int i = 1; i < lines.length; i++) {
                if (!lines[i].isBlank()) {
                    out.add(lines[i].split("\t", -1));
                }
            }
            return out;
        }
    }

    static String verdict(String review, String reply) {
        return ReviewComplaintCoverage.missed(review, reply).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
    }

    /** id, complaint(Y/N), expect, review, reply — the B370 shape; older tables have no complaint column. */
    static Map<String, Object> score(String name, List<String[]> rows, boolean withComplaint, List<String> lines) {
        int agree = 0, miss = 0, over = 0, seen = 0, realY = 0, falseN = 0, nN = 0, allowed = 0, allowable = 0;
        List<String> wrong = new ArrayList<>();
        for (String[] c : rows) {
            String expect = withComplaint ? c[2] : c[1];
            String review = withComplaint ? c[3] : c[2];
            String reply = withComplaint ? c[4] : c[3];
            String got = verdict(review, reply);
            boolean ok = got.equals(expect);
            agree += ok ? 1 : 0;
            if (!ok) {
                wrong.add(c[0]);
                if ("NEEDS_REVIEW".equals(expect)) {
                    miss++;
                } else {
                    over++;
                }
            }
            if (withComplaint) {
                boolean found = !ReviewComplaintCoverage.complaints(review).isEmpty();
                if ("Y".equals(c[1])) {
                    realY++;
                    seen += found ? 1 : 0;
                    if ("COVERED".equals(expect)) {
                        allowable++;
                        allowed += ok ? 1 : 0;
                    }
                } else {
                    nN++;
                    falseN += found ? 1 : 0;
                }
            }
            lines.add(name + "|" + c[0] + "|expect=" + expect + "|got=" + got + "|complaints="
                    + ReviewComplaintCoverage.complaints(review));
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("agree", agree + "/" + rows.size());
        s.put("miss", miss);
        s.put("over", over);
        if (withComplaint) {
            s.put("recognized", seen + "/" + realY);
            s.put("falseComplaint", falseN + "/" + nN);
            s.put("allowedProperReply", allowed + "/" + allowable);
        }
        s.put("wrong", wrong);
        lines.add(name + " " + s);
        return s;
    }

    @Test
    void measure() throws Exception {
        List<String> lines = new ArrayList<>();
        Map<String, Map<String, Object>> all = new LinkedHashMap<>();
        all.put("dev", score("dev", table("review-coverage-dev-b370.tsv"), true, lines));
        List<String[]> holdout = table("review-coverage-holdout-b370.tsv");
        if (holdout != null) {
            all.put("holdout", score("holdout", holdout, true, lines));
        }
        all.put("b369-blind", score("b369-blind", table("review-coverage-blind-b369.tsv"), false, lines));
        all.put("b369-dev", score("b369-dev", table("review-coverage-contrast.tsv"), false, lines));
        all.put("b369-heldout", score("b369-heldout", table("review-coverage-heldout.tsv"), false, lines));
        all.put("b369-fresh", score("b369-fresh", table("review-coverage-fresh-b369.tsv"), false, lines));
        Files.write(Path.of("build/review-b370.txt"), lines, StandardCharsets.UTF_8);
        all.forEach((k, v) -> System.out.println("B370 " + k + " " + v));
        assertThat(all).containsKey("dev");
    }

    /** The dev table (used to write the rules) and B369's sealed 12 rows (whose CB03 · CB04 · CB12 this fixes) all agree. */
    @Test
    void theDevRowsAndB369sTwelveRowsAgreeAndEveryRealComplaintIsRecognized() throws Exception {
        List<String> lines = new ArrayList<>();
        Map<String, Object> dev = score("dev", table("review-coverage-dev-b370.tsv"), true, lines);
        assertThat(dev.get("wrong")).asList().isEmpty();
        assertThat(dev.get("recognized")).isEqualTo("16/16");
        assertThat(dev.get("falseComplaint")).isEqualTo("0/8");
        for (String file : List.of("review-coverage-blind-b369.tsv", "review-coverage-contrast.tsv",
                "review-coverage-heldout.tsv", "review-coverage-fresh-b369.tsv")) {
            assertThat(score(file, table(file), false, lines).get("wrong")).as(file).asList().isEmpty();
        }
    }
}
