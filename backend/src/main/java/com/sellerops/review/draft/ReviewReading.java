package com.sellerops.review.draft;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * <b>What the review's own words say, read before the model writes</b> (B368, 2026-12-12).
 *
 * <p>The draft lane never tells the model the rating (the payload floor in {@code AgentDraftPrompt#reviewUser}), and
 * before this nothing else told it how the review was built either: a ★5 「배송은 빨랐는데 뚜껑이 잘 안 닫혀서 물이 새요」
 * reached it as one sentence, and a thank-you for the fast delivery answered it. This reads the TEXT — never the
 * rating — and hands the model one line: which parts carry a complaint, whether there is praise beside them, or that
 * the review is too short to say anything beyond thanks.
 *
 * <p><b>The cut is root's {@code ReviewComplaintClauses}</b> (sentence ends and concessions; a part is a complaint when
 * it carries a reservation word). The word list is a COPY of root's {@code ReviewTriageRules} reservation words as of
 * b30e7ef36, minus the concession markers that do not name a problem, plus four leak/weight forms the synthetic rows
 * needed (무거 · 새요/새서/새네 · 안 닫 · 걸렸). It lives here, in the drafting lane, on purpose: triage reads no body
 * text (RUBRIC §5) and nothing in this class can move a review between tiers.
 *
 * <p><b>One reading (B371).</b> The parts and whether each is a complaint come from {@link ReviewComplaintCoverage#parts}
 * — the same reading the save/approval check holds the reply to, so a denied flaw (「흠잡을 데 없어요」 · 「불량 없이」)
 * no longer reaches the prompt as a complaint, and a power cut or a burst package no longer goes unnamed. The word list
 * below is that reading's vocabulary. Still a hint to the model: the line asks it to acknowledge a complaint only where
 * the customer really
 * made one. No model; pure.
 */
public final class ReviewReading {

    public enum Kind { SHORT, MIXED, COMPLAINT, PLAIN }

    /** Shorter than this is a fragment, not a complaint (「ㅠ」, 「좀」). */
    static final int MIN_CHARS = 4;
    /** At or under this many letters (spaces and punctuation removed) a review says no more than its mood. */
    static final int SHORT_LETTERS = 6;

    static final Pattern CUT = Pattern.compile(
            "[.!?~。｡\\n]+|(?<=지만|데|다만|하지만|그러나|으나|빼고는|빼곤|빼고)[,\\s]+");
    private static final Set<String> NOT_A_PROBLEM = Set.of("다만", "하지만", "지만", "는데", "은데", "근데", "그런데",
            "그러나", "으나", "데", "던지", "던져", "조금", "좀", "약간", "...");
    private static final List<String> WORDS = List.of(
            "다만", "하지만", "지만", "는데", "은데", "근데", "그런데", "그러나", "아쉽", "아쉬", "별로", "그닥", "그다지", "글쎄", "실망", "불만",
            "불편", "단점", "보완", "개선", "문제", "불량", "하자", "파손", "고장", "찢", "찌그러", "깨져", "깨짐", "흠집", "기스", "얼룩", "오염",
            "냄새", "늦", "느려", "지연", "누락", "오배송", "빠져", "부족", "다르", "달라", "설명과", "사진과", "안 되", "안되", "안 돼", "안돼", "않",
            "못", "없어", "없네", "없음", "떨어", "약해", "약하", "약간", "조금", "좀", "얇", "비싸", "작아", "작네", "커서", "헐거", "뻑뻑", "빡빡",
            "들뜨", "뜨고", "뜨네", "휘어", "교환", "환불", "반품", "재발송", "ㅠ", "ㅜ", "흠", "ㅡㅡ", "-_-", "씹", "걸리", "빼고", "안좋",
            "안 좋", "비추", "으나", "하급", "최악", "...", "깨졌", "깨진", "깨지", "데", "던지", "던져", "그럭저럭", "보통", "그냥그", "그냥 그",
            "벗겨지", "벗겨졌", "벗겨져", "까졌", "까져", "변색되", "변색됐", "변색돼", "녹슬었", "녹슬어", "녹이 슬",
            "갈라", "크랙", "실금", "부서", "터짐",
            // B368 additions (synthetic rows RV-05/07/08/09), not root's list.
            "무거", "새요", "새서", "새네", "샌다", "안 닫", "안닫", "걸렸");
    static final List<String> PROBLEM_WORDS = WORDS.stream().filter(w -> !NOT_A_PROBLEM.contains(w)).toList();

    private final Kind kind;
    private final List<String> complaints;

    private ReviewReading(Kind kind, List<String> complaints) {
        this.kind = kind;
        this.complaints = List.copyOf(complaints);
    }

    public Kind kind() {
        return kind;
    }

    public List<String> complaints() {
        return complaints;
    }

    public static ReviewReading of(String body) {
        if (body == null || body.isBlank()) {
            return new ReviewReading(Kind.SHORT, List.of());
        }
        // B371: the parts and their reading are the save/approval check's own (ReviewComplaintCoverage#parts) — the prompt
        // never names a complaint the check would not hold the reply to, and never misses one it would.
        List<String> complaints = new ArrayList<>();
        boolean otherPart = false;
        for (ReviewComplaintCoverage.Part part : ReviewComplaintCoverage.parts(body)) {
            if (!part.complaint()) {
                otherPart = true;
            } else if (!complaints.contains(part.text())) {
                // Every complaint part, uncapped: the check marks a reply that misses the third, so the prompt names it.
                complaints.add(part.text());
            }
        }
        if (!complaints.isEmpty()) {
            return new ReviewReading(otherPart ? Kind.MIXED : Kind.COMPLAINT, complaints);
        }
        int letters = body.replaceAll("[^\\p{L}\\p{N}]", "").length();
        return new ReviewReading(letters <= SHORT_LETTERS ? Kind.SHORT : Kind.PLAIN, List.of());
    }

    /**
     * The one line the model reads under 「후기 읽기」, or null when the review is plain and there is nothing to add. The
     * quoted parts are the customer's own words, already in the payload above it — nothing new leaves.
     */
    public String promptLine() {
        return switch (kind) {
            case SHORT -> "짧은 후기입니다. 후기에 없는 상품 특징이나 사용 경험을 지어내지 말고, 짧게 감사만 쓰세요.";
            case MIXED -> "만족한 점과 불편한 점이 함께 있는 후기입니다. 불편한 점으로 보이는 부분: " + quoted()
                    + ". 좋았던 점에 감사하고, 불편한 점도 빠뜨리지 말고 공감·사과하세요(실제로 불편을 말한 경우에만)." + each();
            case COMPLAINT -> "불편을 말한 후기입니다. 불편한 점으로 보이는 부분: " + quoted()
                    + ". 그 불편에 공감·사과하세요(실제로 불편을 말한 경우에만)." + each();
            case PLAIN -> null;
        };
    }

    /** B371: with more than one part, every one is named — the save check marks a reply that skips any of them. */
    private String each() {
        return complaints.size() > 1 ? " 위 " + complaints.size() + "곳을 하나씩 모두 다루세요." : "";
    }

    private String quoted() {
        return String.join(" · ", complaints.stream().map(c -> "「" + c + "」").toList());
    }
}
