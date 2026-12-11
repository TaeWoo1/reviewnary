package com.sellerops.review.draft;

import static org.assertj.core.api.Assertions.assertThat;

import com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever.ScopedPassage;
import com.sellerops.knowledge.KnowledgeScope;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * B369 — the claim check (H08/H18 and the general-period conditions), complaint coverage, and verified citations, each
 * against tables fixed BEFORE the rules were written (hashes in the job's {@code b369/frozen-sha256.txt}). Dev tables are
 * asserted; the {@code *-heldout*} tables were written at the same time, never tuned on, and are only MEASURED here
 * ({@code build/review-b369-heldout.txt}).
 */
class ReviewB369ContrastTest {

    static List<String[]> table(String name) throws Exception {
        try (InputStream in = ReviewB369ContrastTest.class.getResourceAsStream("/review/" + name)) {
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

    /** As the composer judges a reply: remedy nouns, then the claim check. */
    static boolean holds(String reply, String review, List<String> grounds) {
        return !ReviewClaimGuard.unsupportedClaims(reply, grounds).isEmpty()
                || !ReviewReplyClaimCheck.unsupported(reply, review, grounds).isEmpty();
    }

    static String claim(String[] c) {
        return holds(c[5], c[3], c[4].isBlank() ? List.of() : List.of(c[4])) ? "HOLD" : "PASS";
    }

    @Test
    void theClaimDevRowsAgreeAndTheOnlyWrongConditionRowsAreTheTwoDocumentedOnes() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String file : List.of("review-claim-contrast-b369.tsv", "review-claim-conditions-b369.tsv")) {
            for (String[] c : table(file)) {
                if (!claim(c).equals(c[2])) {
                    wrong.add(c[1]);
                }
            }
        }
        // NC02 (a ground with no 「배송」 word is not read as a delivery period: conservative) and NC12 (the measured-item
        // path predates B369 and is not condition-aware) — both as in B368, reported, not tuned away.
        assertThat(wrong).containsExactlyInAnyOrder("NC02", "NC12");
    }

    /** B368's 24 held-out rows (H08 and H18 were its two over-holds) and every existing HOLD row still held. */
    @Test
    void b368RowsAllAgreeAndEveryExistingHoldIsKept() throws Exception {
        int holds = 0;
        int kept = 0;
        List<String> wrong = new ArrayList<>();
        for (ReviewReplyClaimCheckTest.Row r : ReviewReplyClaimCheckTest.rows()) {
            String got = ReviewReplyClaimCheckTest.judge(r);
            if (!got.equals(r.expect())) {
                wrong.add(r.id());
            }
            if ("HOLD".equals(r.expect())) {
                holds++;
                kept += "HOLD".equals(got) ? 1 : 0;
            }
        }
        System.out.println("B369 existing holds kept " + kept + "/" + holds);
        assertThat(wrong).isEmpty();
        assertThat(kept).isEqualTo(holds);
    }

    @Test
    void theCoverageDevRowsAgree() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String[] c : table("review-coverage-contrast.tsv")) {
            String got = ReviewComplaintCoverage.missed(c[2], c[3]).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
            if (!got.equals(c[1])) {
                wrong.add(c[0] + "=" + got);
            }
        }
        assertThat(wrong).isEmpty();
    }

    /**
     * After the one coverage round (ending and synonym normalization, prior expectations): the fresh set (frozen before the
     * round) and the held-out set (measured blind first — 6/10, kept in the job's {@code heldout-blind-b369.txt}) are now
     * regression tables. The separate agent's blind set stays measured only.
     */
    @Test
    void afterTheCoverageRoundTheFreshAndSeenHeldOutRowsAgree() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String file : List.of("review-coverage-fresh-b369.tsv", "review-coverage-heldout.tsv")) {
            for (String[] c : table(file)) {
                String got = ReviewComplaintCoverage.missed(c[2], c[3]).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
                if (!got.equals(c[1])) {
                    wrong.add(c[0] + "=" + got);
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    /** A clause that names the complaint and an apology word but DENIES the complaint (다행 · 문제없) answers nothing. */
    @Test
    void aClauseThatDeniesTheComplaintDoesNotAnswerIt() {
        assertThat(ReviewComplaintCoverage.missed("뚜껑에서 물이 새요.",
                "물이 새는 문제는 없으셨다니 다행이고 불편하셨다면 죄송합니다.")).containsExactly("뚜껑에서 물이 새요");
    }

    /**
     * H08's exemption is for the clause that restates the customer (「무게가 부담되셨군요」) — never for the seller's own
     * statement of the same attribute beside it (「무게가 가벼운 편입니다」), which still needs a ground.
     */
    @Test
    void theRestatedAttributeExemptionNeverReachesTheSellersOwnClause() {
        assertThat(holds("무게가 부담되셨군요. 솔직한 후기 감사합니다.", "생각보다 무거워요.", List.of())).isFalse();
        assertThat(holds("무게가 부담되셨군요. 이 제품은 무게가 가벼운 편입니다.", "생각보다 무거워요.", List.of())).isTrue();
        // Held by the attribute rule alone (「무게」, no fact ending): the sentence that shows the exemption stays in its clause.
        assertThat(holds("무게가 부담되셨군요. 무게는 적당하게 설계했습니다.", "생각보다 무거워요.", List.of())).isTrue();
    }

    /** Every complaint found in any table names at least one topic — a complaint no reply could ever answer is a defect. */
    @Test
    void everyComplaintHasATopic() throws Exception {
        List<String> empty = new ArrayList<>();
        for (String file : List.of("review-coverage-contrast.tsv", "review-coverage-heldout.tsv",
                "review-coverage-fresh-b369.tsv", "review-coverage-blind-b369.tsv", "review-coverage-dev-b370.tsv",
                "review-coverage-holdout-b370.tsv", "review-coverage-dev-b371.tsv", "review-coverage-dev-b371b.tsv",
                "review-coverage-dev-b371c.tsv", "review-coverage-holdout-b371.tsv")) {
            int col = file.contains("b370") || file.contains("b371") ? 3 : 2;
            for (String[] c : table(file)) {
                // B371: a summary part (「문제 없이 쓰진 못했어요」) has no topic by design; any acknowledgement answers it.
                for (ReviewComplaintCoverage.Part part : ReviewComplaintCoverage.parts(c[col])) {
                    if (part.complaint() && !part.summary() && ReviewComplaintCoverage.topicsOf(part.text()).isEmpty()) {
                        empty.add(c[0] + ":" + part.text());
                    }
                }
            }
        }
        // B371 residual, measured once on the sealed holdout and not tuned: 「별 탈 없었습니다」 (a denied 「탈」 outside the
        // summary shape) is read as a complaint with no topic. Pinned so that any NEW topic-less complaint still fails.
        assertThat(empty).containsExactly("H16:별 탈 없었습니다");
    }

    /** One citation row, judged the composer's way: kept = verified and drawn on; grounds = kept only. */
    record Cited(boolean hold, Set<String> cited, String basis) {
    }

    static Cited cite(String[] c) {
        List<ScopedPassage> shown = new ArrayList<>();
        if (!"-".equals(c[2])) {
            for (String p : c[2].split(" ‖ ")) {
                boolean past = p.startsWith("PAST|");
                String[] ht = p.replaceFirst("^PAST\\|", "").split("::", 2);
                shown.add(new ScopedPassage(past ? KnowledgeScope.PAST_ANSWER : KnowledgeScope.PRODUCT, ht[0], ht[1],
                        null, null, null, 1.0, null, null));
            }
        }
        List<ReviewUse> used = new ArrayList<>();
        if (!"-".equals(c[3])) {
            for (String u : c[3].split(";;")) {
                String[] iq = u.split("=", 2);
                used.add(new ReviewUse(iq[0], iq[1]));
            }
        }
        ReviewUsedEvidence.Kept kept = ReviewUsedEvidence.kept(shown, used, c[4], c[1]);
        Set<String> ids = new TreeSet<>();
        kept.passages().forEach(p -> ids.add(Integer.toString(shown.indexOf(p) + 1)));
        return new Cited(holds(c[4], c[1], kept.texts()), ids, kept.passages().isEmpty() ? "THANKS_ONLY" : "GROUNDED");
    }

    static boolean agrees(String[] c, Cited got) {
        boolean expHold = "HOLD".equals(c[7]);
        if (got.hold() != expHold) {
            return false;
        }
        if (expHold) {
            return true;
        }
        Set<String> exp = new TreeSet<>("-".equals(c[5]) ? List.of() : List.of(c[5].split(",")));
        return exp.equals(got.cited()) && c[6].equals(got.basis());
    }

    @Test
    void theCitationDevAndCounterexampleRowsAgree() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String file : List.of("review-citation-contrast.tsv", "review-citation-counter-b369.tsv")) {
            for (String[] c : table(file)) {
                Cited got = cite(c);
                if (!agrees(c, got)) {
                    wrong.add(c[0] + "=" + got);
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    /** The held-out tables: measured and written out, never asserted row by row. */
    @Test
    void theHeldOutTablesAreMeasured() throws Exception {
        List<String> lines = new ArrayList<>();
        TreeMap<String, int[]> score = new TreeMap<>();
        for (String[] c : table("review-claim-heldout-b369.tsv")) {
            String got = claim(c);
            tally(score, "claim", got.equals(c[2]), "PASS".equals(c[2]) && "HOLD".equals(got));
            lines.add(c[1] + "|expect=" + c[2] + "|got=" + got);
        }
        // Written by a separate agent from the spec alone, hash-sealed, opened once after the coverage round was frozen.
        for (String[] c : table("review-coverage-blind-b369.tsv")) {
            String got = ReviewComplaintCoverage.missed(c[2], c[3]).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
            tally(score, "coverage-blind", got.equals(c[1]), "COVERED".equals(c[1]) && "NEEDS_REVIEW".equals(got));
            lines.add(c[0] + "|expect=" + c[1] + "|got=" + got + "|missed="
                    + ReviewComplaintCoverage.missed(c[2], c[3]));
        }
        for (String[] c : table("review-coverage-fresh-b369.tsv")) {
            String got = ReviewComplaintCoverage.missed(c[2], c[3]).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
            tally(score, "coverage-fresh", got.equals(c[1]), "COVERED".equals(c[1]) && "NEEDS_REVIEW".equals(got));
            lines.add(c[0] + "|expect=" + c[1] + "|got=" + got + "|missed="
                    + ReviewComplaintCoverage.missed(c[2], c[3]));
        }
        for (String[] c : table("review-coverage-heldout.tsv")) {
            String got = ReviewComplaintCoverage.missed(c[2], c[3]).isEmpty() ? "COVERED" : "NEEDS_REVIEW";
            tally(score, "coverage", got.equals(c[1]), "COVERED".equals(c[1]) && "NEEDS_REVIEW".equals(got));
            lines.add(c[0] + "|expect=" + c[1] + "|got=" + got + "|missed="
                    + ReviewComplaintCoverage.missed(c[2], c[3]));
        }
        for (String[] c : table("review-citation-heldout.tsv")) {
            Cited got = cite(c);
            tally(score, "citation", agrees(c, got), false);
            lines.add(c[0] + "|expect=" + c[5] + "/" + c[6] + "/" + c[7] + "|got=" + got);
        }
        score.forEach((k, v) -> lines.add(k + " agree " + v[0] + "/" + v[1] + " overFlagOrHold " + v[2]));
        Files.write(Path.of("build/review-b369-heldout.txt"), lines, StandardCharsets.UTF_8);
        lines.forEach(l -> System.out.println("B369-HELDOUT " + l));
        assertThat(score.get("claim")[1]).isEqualTo(10);
        assertThat(score.get("coverage")[1]).isEqualTo(10);
        assertThat(score.get("citation")[1]).isEqualTo(8);
    }

    private static void tally(TreeMap<String, int[]> score, String key, boolean agree, boolean over) {
        int[] n = score.computeIfAbsent(key, k -> new int[3]);
        n[1]++;
        n[0] += agree ? 1 : 0;
        n[2] += over ? 1 : 0;
    }
}
