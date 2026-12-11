package com.sellerops.review.draft;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B371 — one reading of the review for the draft prompt ({@link ReviewReading}) and the save/approval check
 * ({@link ReviewComplaintCoverage}); power cut-outs, burst packages, the summary double negative beside a concrete
 * complaint, an intended stop, an intended opening, separate complaints, a reply that only shares a topic word. The dev
 * table was fixed before the rules; the holdout was written by a separate agent from the spec alone and is only
 * MEASURED. Counts go to {@code build/review-b371.txt}.
 */
class ReviewB371ContrastTest {

    static final List<String> B370_SHAPED = List.of("review-coverage-dev-b371.tsv", "review-coverage-dev-b371b.tsv",
            "review-coverage-dev-b371c.tsv", "review-coverage-holdout-b371.tsv",
            "review-coverage-dev-b370.tsv", "review-coverage-holdout-b370.tsv");
    static final List<String> B369_SHAPED = List.of("review-coverage-blind-b369.tsv", "review-coverage-contrast.tsv",
            "review-coverage-heldout.tsv", "review-coverage-fresh-b369.tsv");

    /** Rows where the prompt's reading and the save check do not quote the same complaint parts. */
    static int readingDisagreements(List<String[]> rows, int col, List<String> lines, String name) {
        int n = 0;
        for (String[] c : rows) {
            List<String> coverage = ReviewComplaintCoverage.complaints(c[col]);
            List<String> reading = ReviewReading.of(c[col]).complaints();
            if (!reading.equals(coverage)) {
                n++;
                lines.add(name + "|" + c[0] + "|READING≠COVERAGE|reading=" + reading + "|coverage=" + coverage);
            }
        }
        return n;
    }

    static Map<String, Map<String, Object>> measureAll(List<String> lines) throws Exception {
        Map<String, Map<String, Object>> all = new LinkedHashMap<>();
        for (String file : B370_SHAPED) {
            List<String[]> rows = ReviewB370ContrastTest.table(file);
            if (rows == null) {
                continue;
            }
            Map<String, Object> s = ReviewB370ContrastTest.score(file, rows, true, lines);
            s.put("readingDisagree", readingDisagreements(rows, 3, lines, file));
            all.put(file, s);
        }
        for (String file : B369_SHAPED) {
            List<String[]> rows = ReviewB370ContrastTest.table(file);
            Map<String, Object> s = ReviewB370ContrastTest.score(file, rows, false, lines);
            s.put("readingDisagree", readingDisagreements(rows, 2, lines, file));
            all.put(file, s);
        }
        return all;
    }

    @Test
    void measure() throws Exception {
        List<String> lines = new ArrayList<>();
        Map<String, Map<String, Object>> all = measureAll(lines);
        all.forEach((k, v) -> lines.add("SUMMARY " + k + " " + v));
        Files.write(Path.of("build/review-b371.txt"), lines, StandardCharsets.UTF_8);
        all.forEach((k, v) -> System.out.println("B371 " + k + " " + v));
        assertThat(all).containsKey("review-coverage-dev-b371.tsv");
    }

    /**
     * The three dev tables (fixed before their rules) and every earlier table agree, and on EVERY table — the sealed
     * holdout included — the prompt's reading quotes exactly the parts the save check holds the reply to.
     */
    @Test
    void theDevAndEarlierTablesAgreeAndThePromptReadsTheSameParts() throws Exception {
        List<String> lines = new ArrayList<>();
        Map<String, Map<String, Object>> all = measureAll(lines);
        all.forEach((file, s) -> assertThat(s.get("readingDisagree")).as(file).isEqualTo(0));
        all.forEach((file, s) -> {
            if (!file.contains("holdout-b371")) {
                assertThat(s.get("wrong")).as(file).asList().isEmpty();
            }
        });
        assertThat(all.get("review-coverage-dev-b371.tsv").get("recognized")).isEqualTo("22/22");
        assertThat(all.get("review-coverage-dev-b371.tsv").get("falseComplaint")).isEqualTo("0/8");
    }

    /** The prompt names every part the check holds the reply to — the third included — and says how many. */
    @Test
    void thePromptNamesTheThirdComplaintToo() {
        ReviewReading r = ReviewReading.of("배송이 늦었고 뚜껑이 헐거워요. 물도 새요.");
        assertThat(r.complaints()).containsExactly("배송이 늦었고", "뚜껑이 헐거워요", "물도 새요");
        assertThat(r.promptLine()).contains("「물도 새요」").contains("3곳");
        assertThat(ReviewReading.of("뚜껑에서 물이 새요.").promptLine()).doesNotContain("곳을");
    }

    /**
     * An acknowledgement word under negation reassures; it acknowledges nothing. Here the complaint names no defect
     * family, so the topic rule alone would let 「버튼」 + 「불편」 through.
     */
    @Test
    void aNegatedAcknowledgementDoesNotAnswer() {
        assertThat(ReviewComplaintCoverage.missed("버튼이 뻑뻑해요.", "버튼도 불편 없이 쓰시도록 하겠습니다."))
                .containsExactly("버튼이 뻑뻑해요");
        assertThat(ReviewComplaintCoverage.missed("버튼이 뻑뻑해요.", "버튼이 뻑뻑해 불편하셨겠어요. 죄송합니다.")).isEmpty();
    }
}
