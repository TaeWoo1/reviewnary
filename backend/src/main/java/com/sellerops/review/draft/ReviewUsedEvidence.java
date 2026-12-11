package com.sellerops.review.draft;

import com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever.ScopedPassage;
import com.sellerops.knowledge.KnowledgeScope;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>What a generated review reply actually stands on</b> (B369, 2026-12-12) — the passages the writer cited, verified
 * against the passages it was SHOWN, separated from the candidates.
 *
 * <p>Before this, every passage the retrieval handed the model was recorded as the draft's citation and every one of
 * them could authorize a claim: a thank-you that used none of them showed three sources and 「근거 있음」, and a figure
 * the model invented passed the claim check if any candidate happened to contain it.
 *
 * <p><b>The verification is root's {@code ReviewEvidenceBundle#chosen}, ported</b> (reply agent v12, 2026-11-01): the
 * name must be one of this call's 「근거 n」, and the quote — letters and digits, with a mark beside a digit kept as part
 * of the number ({@link #words}) — must be a piece of THAT passage at least {@value #MIN_QUOTE} characters long. Two
 * rules are this lane's own:
 * <ul>
 *   <li><b>A past answer is never a ground.</b> The prompt says it is wording only; root keeps it out of the bundle. A
 *       citation that names one is refused like a name that does not exist.</li>
 *   <li><b>A citation is kept only if the reply draws on its quote</b> — a figure of the quote appears in the reply, or
 *       a content word of it does ({@link #drawnOn}). A real sentence the reply never used is not what the reply
 *       stands on, and showing it would be the same over-citation this class exists to end. This is structural, not a
 *       reading of meaning: a reply that paraphrases a passage beyond every word of it loses that citation — and with
 *       it the ground, so a claim in it is held rather than passed.</li>
 * </ul>
 * The SAME kept set is the claim check's evidence, the version's citations and its basis. Pure; no I/O, no model.
 */
public final class ReviewUsedEvidence {

    /** A quote shorter than this proves nothing about which sentence was read (root's value). */
    static final int MIN_QUOTE = 6;

    /** The passages kept, in the order they were shown; and how many citations were refused. */
    public record Kept(List<ScopedPassage> passages, int refused) {
        public List<String> texts() {
            return passages.stream().map(ScopedPassage::text).toList();
        }
    }

    private ReviewUsedEvidence() {
    }

    /** The name a shown passage is cited by: its 1-based position, as {@code AgentDraftPrompt#reviewUser} numbers it. */
    static String nameOf(int index) {
        return "근거 " + (index + 1);
    }

    public static Kept kept(List<ScopedPassage> shown, List<ReviewUse> used, String reply, String review) {
        List<ScopedPassage> passages = shown == null ? List.of() : shown;
        Set<Integer> keep = new LinkedHashSet<>();
        int refused = 0;
        for (ReviewUse u : used == null ? List.<ReviewUse>of() : used) {
            int at = u == null || u.id() == null ? -1 : indexOf(passages, u.id().strip());
            String quote = u == null ? "" : words(u.quote());
            if (at < 0 || passages.get(at).scope() == KnowledgeScope.PAST_ANSWER || quote.length() < MIN_QUOTE
                    || !words(passages.get(at).text()).contains(quote) || !drawnOn(u.quote(), reply, review)) {
                refused++;
                continue;
            }
            keep.add(at);
        }
        List<ScopedPassage> out = new ArrayList<>();
        for (int i = 0; i < passages.size(); i++) {
            if (keep.contains(i)) {
                out.add(passages.get(i));
            }
        }
        return new Kept(List.copyOf(out), refused);
    }

    private static int indexOf(List<ScopedPassage> passages, String id) {
        for (int i = 0; i < passages.size(); i++) {
            if (nameOf(i).equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** A whole number: never a piece of a longer one (「6」 is not in 「16」, nor 「2」 in 「1~2」). */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\d.,~\\-])\\d+(?:[.,~\\-]\\d+)*(?![\\d.,~\\-])");
    /** Endings and particles stripped off a word to reach its content (보냉됩니다 → 보냉, 자연광에서 → 자연광). */
    private static final Pattern TAIL = Pattern.compile(
            "(?:했습니다|하였습니다|됩니다|합니다|입니다|습니다|해요|돼요|되며|하며|되고|하고|하는|되는|이며|에서|으로|부터|까지|에게"
                    + "|과|와|은|는|이|가|을|를|도|의|에|로|며|고)$");
    /** Words too common in this lane to show that a sentence was read. */
    private static final Set<String> COMMON = Set.of("합성", "제품", "상품", "고객", "고객님", "주문", "보통", "사용", "가능");

    /**
     * Whether the reply uses the quoted sentence for something the review did not already say: a WHOLE figure of the
     * quote (number and unit, 「6시간」 — never 「6」 inside 「16시간」) that the reply states and the review does not, or a
     * content word of it (two letters or more, endings and particles removed, not a word every reply in this lane carries)
     * that the reply has and the review does not. A word the customer wrote (「보냉이 좋아요」 → 「보냉에 만족하셨다니」) is
     * the reply restating the customer, not drawing on the passage — so that citation counts for nothing (B369).
     */
    static boolean drawnOn(String quote, String reply, String review) {
        if (quote == null || reply == null) {
            return false;
        }
        String r = reply.replaceAll("\\s+", "");
        String v = review == null ? "" : review.replaceAll("\\s+", "");
        Set<String> replyFigures = figuresOf(reply);
        Set<String> reviewFigures = figuresOf(review);
        for (String figure : figuresOf(quote)) {
            if (replyFigures.contains(figure) && !reviewFigures.contains(figure)) {
                return true;
            }
        }
        for (String token : quote.split("[\\s·,.!?]+")) {
            String stem = token.replaceAll("[^\\p{IsHangul}\\p{IsAlphabetic}]", "");
            String cut = TAIL.matcher(stem).replaceFirst("");
            if (cut.length() >= 2 && !COMMON.contains(cut) && r.contains(cut) && !v.contains(cut)) {
                return true;
            }
        }
        return false;
    }

    /** Whole figures with their units (the claim check's own reading, 「1~2일」 kept whole), and whole bare numbers. */
    private static Set<String> figuresOf(String text) {
        Set<String> out = new java.util.HashSet<>();
        if (text == null) {
            return out;
        }
        for (String sentence : text.split("(?<=[.!?~])\\s+|\\n+")) {
            ReviewReplyClaimCheck.measures(sentence).forEach(m -> out.add(m.figure()));
        }
        Matcher n = NUMBER.matcher(text);
        while (n.find()) {
            out.add("#" + n.group());
        }
        return out;
    }

    /**
     * What a quote and its passage are compared by (root's {@code ReviewEvidenceBundle#words}): letters and digits,
     * lower case — and every mark that sits next to a digit, because there it is part of the number (「1.5mm」 quoted as
     * 「15mm」, 「1~2일」 as 「12일」 must not pass). A comma or a space between words is not.
     */
    static String words(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(Character.toLowerCase(c));
            } else if (!Character.isWhitespace(c) && (digitAt(s, i - 1) || digitAt(s, i + 1))) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean digitAt(String s, int i) {
        return i >= 0 && i < s.length() && Character.isDigit(s.charAt(i));
    }
}
