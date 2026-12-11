package com.sellerops.review.draft;

import com.sellerops.inquiry.draft.InquiryClaimGuard;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>What a generated review reply may not say on the seller's behalf</b> — checked on the model's text before it is
 * saved (B368, 2026-12-12).
 *
 * <p><b>The distinction comes first; the word lists only serve it.</b> Every sentence is one of two things:
 * <ul>
 *   <li><b>a restatement of the customer</b> — decided per CLAUSE ({@link #clauses}): its predicate is honorific about the customer (셨 · 셔서 · 시겠 · 시군 ·
 *       시다니 · 시길): 「하루 만에 받으셨다니」, 「3일이나 기다리셨군요」, 「불편하셨겠어요」. It may reuse what the REVIEW
 *       said — its numbers, its delivery words — and nothing else;</li>
 *   <li><b>the seller's own statement</b> — everything else. It may state only what a passage the drafter was shown
 *       states, and some things it may never state here at all.</li>
 * </ul>
 *
 * <p><b>Rules, by what could authorize the claim:</b>
 * <ul>
 *   <li><b>Seller promises</b> (「~하겠습니다」 · 「~드릴게요」, and the inquiry lane's follow-up forms): held, unless a
 *       passage contains that same sentence — content and conditions — verbatim. A passage that merely shares a verb
 *       (「보내 드립니다」 for a generic packing policy) does not let the reply promise this customer anything.</li>
 *   <li><b>This order's state and date</b> (발송·출고·처리 완료, 「고객님 주문은 … 도착합니다」): ALWAYS held in a seller
 *       statement. This lane has no order record, and a general policy (「당일 출고」, 「보통 1~2일」) is not this
 *       order's state. Only a restatement of the customer that quotes the review's own words passes.</li>
 *   <li><b>Figures</b>: a seller statement's figure passes only when one passage sentence states the SAME measured
 *       item (너비 ≠ 높이, 배송 기간 ≠ 도착), the same unit, the same whole value (「1~2일」 ≠ 「2일」) and the same
 *       option names (대형 ≠ 소형). A figure with no measured item beside it is never authorized by a passage. A
 *       restatement may reuse a figure the review wrote — only inside the honorific clause itself. 「일주일」 → 「7일」
 *       is held: equivalence is not understood.</li>
 *   <li><b>Dates as general policy</b> (「평일 오후 2시 이전 주문은 당일 출고됩니다」): a seller statement may repeat a
 *       date word a passage uses, when the sentence is not about this customer's order.</li>
 *   <li><b>Product-attribute words</b> (재질 · 보냉 · 방수 …): held when neither the review nor a passage names them —
 *       per clause. A restatement may name the attribute the customer described in other words, from a small closed
 *       family ({@link #FAMILY}: 「무거워요」 → 「무게가 부담되셨군요」); a seller clause may not (B369).</li>
 *   <li><b>The general delivery period</b> (B369): 「보통 1~2일이면 받으실 수 있는데」 has no measured item of its own; with
 *       a generality word, a receipt verb and nothing about this order, a date or a state in its clause, it is 배송, and
 *       passes only against a ground sentence that states 배송 as a general period with the same figure — and with the same
 *       conditions (region, time of ordering, kind of product: {@link #conditionsIn}), none dropped, swapped or added.</li>
 *   <li><b>Cause, usage advice and product-fact sentences</b>: held ONLY on the no-evidence path. With evidence present
 *       they are not compared against it — a grounded draft is not verified sentence by sentence here.</li>
 * </ul>
 * Reused unchanged from {@link InquiryClaimGuard}: its follow-up promise, photo/order-number request and remedy
 * findings. Its FIGURE finding is NOT used — it matches a number's value only, which is exactly the 350mL/350g hole.
 *
 * <p>Closed patterns miss what they do not list. This is a floor under the prompt, not a proof of a safe reply; the
 * seller still reads, edits and approves every one. Pure: no I/O, no model, no state.
 */
public final class ReviewReplyClaimCheck {

    public enum Kind { SELLER_PROMISE, CUSTOMER_ACTION, REMEDY, FIGURE, COMMITMENT, ORDER_STATE, SCHEDULE, CAUSE,
        PRODUCT_FACT, USAGE }

    public record Finding(Kind kind, String matched) {
    }

    /** The customer is the subject of the predicate. Attributive honorifics (주문하신 · 만족하실) do not count. */
    private static final Pattern RESTATES = Pattern.compile("셨|셔서|시겠|시군|시다니|시길");

    /** A volitional/future ending: 겠 · ~ㄹ게요. */
    private static final Pattern WILL = Pattern.compile("겠(?:습니다|어요|다|음)|[가-힣](?:게|께)(?:요|용)");
    /** 겠 that is a wish, a request or a thank-you, not a promise. 셨겠 · 시겠 are the customer's feeling. */
    private static final List<String> WILL_EXEMPT = List.of("좋겠", "부탁드리겠", "감사하겠", "기쁘겠", "반갑겠",
            "행복하겠", "바라겠", "모르겠");

    /** A state only the order record knows. */
    private static final List<Pattern> STATE = List.of(
            Pattern.compile("(?:배송|발송|출고|주문|교환|환불|반품|취소|접수|처리|입고|회수)(?:이|가|은|는|을|를|로|으로)?"
                    + "(?:완료|처리되|처리됐|처리했|처리해드렸|접수되|접수됐)"),
            Pattern.compile("(?:발송|출고|입고|접수|처리|환불|취소|회수|배송|도착)(?:이|가)?(?:되었|됐|되어있|돼있|했습|하였|해드렸)"),
            Pattern.compile("완료(?:되었|됐|했|하였|처리)"),
            Pattern.compile("(?:정상|이미)(?:적으로)?(?:배송|발송|출고|처리|접수|환불|교환|취소)"),
            Pattern.compile("주문내역|확인결과|조회결과|송장|운송장|택배사|물류센터"));
    /** The sentence is about THIS customer's order. */
    private static final Pattern THIS_ORDER = Pattern.compile(
            "고객님(?:의)?(?:주문|상품|택배)|주문하신|구매하신|보내드린|받으실상품");
    private static final Pattern ORDER_VERB = Pattern.compile("출고|발송|도착|배송|입고|처리|접수");
    /** A date or a deadline. Matched on spaced text so 「다음 주문」 is not 「다음 주」. */
    private static final Pattern SCHEDULE = Pattern.compile(
            "오늘|내일|모레|금일|익일|당일|이번 ?주|다음 ?주(?!문)|주말|영업일|이내|예정|빠른 ?시일|조만간");

    /** A figure: a number (or a range) and its unit. Longer units first; a Latin unit must end there. */
    private static final Pattern FIGURE = Pattern.compile(
            "(\\d+(?:[.,]\\d+)?)(?:\\s*[~\\-]\\s*(\\d+(?:[.,]\\d+)?))?\\s*"
                    + "(mm|cm|km|ml|kg|oz|g|l|m|w|리터|미터|센티|온스|킬로|그램|개월|시간|일|분|초|주|년|개|원|%|호|장|매|박스|세트|회"
                    + "|도|℃|인치|병|팩|번|시)(?![a-z])", Pattern.CASE_INSENSITIVE);

    private static final Pattern CAUSE = Pattern.compile(
            "원인|때문|탓|(?<!확)인해|(?<!확)인한|사정으로|과정에서|실수로|착오로|오류로|물량|폭주|(?:으로|로) ?보입니다|(?:으로|로) ?보여요"
                    + "|불량(?:으로|이)");
    private static final Pattern USAGE = Pattern.compile(
            "(?<!주)시면 ?(?:됩니다|돼요|좋습니다|좋아요|편합니다|편해요|더|훨씬|오래)|사용법|사용 ?방법|세척 ?방법|보관 ?방법|권장");
    private static final Pattern FACT_END = Pattern.compile(
            "(?:됩니다|않습니다|없습니다|있습니다|입니다|않아요|없어요|있어요|돼요|이에요|예요|거예요)\\s*$");
    private static final List<String> FACT_EXEMPT = List.of("감사", "고맙", "죄송", "기쁘", "기쁩", "기뻐", "다행", "바랍",
            "드립", "드려요", "반갑", "행복", "응원", "힘이", "도움이", "영광", "감동", "아쉽", "속상");
    static final List<String> ATTRIBUTES = List.of("재질", "소재", "성분", "원산지", "국산", "수입", "인증", "스테인리스",
            "친환경", "무독성", "방수", "보냉", "보온", "내구성", "용량", "무게", "사이즈", "규격", "식기세척기", "전자레인지",
            "세척", "튼튼", "가벼운", "가볍");

    private ReviewReplyClaimCheck() {
    }

    /**
     * @param reply    the generated reply
     * @param review   the review text the model was shown (already redacted)
     * @param evidence the passage texts the model was shown; empty on the thanks-only path
     * @return the findings; empty when the reply is clean
     */
    public static List<Finding> unsupported(String reply, String review, List<String> evidence) {
        if (reply == null || reply.isBlank()) {
            return List.of();
        }
        List<String> grounds = evidence == null ? List.of() : evidence;
        String reviewText = review == null ? "" : review;
        List<Finding> found = new ArrayList<>();
        for (InquiryClaimGuard.Violation v : InquiryClaimGuard.unsupportedClaims(reply, grounds, List.of(), reviewText)) {
            if (v.kind() != InquiryClaimGuard.Kind.FIGURE) {
                found.add(new Finding(Kind.valueOf(v.kind().name()), v.matched()));
            }
        }
        String reviewSquashed = squash(reviewText);
        String groundsSquashed = squash(String.join(" ", grounds));
        List<Measure> groundMeasures = new ArrayList<>();
        grounds.forEach(g -> sentences(g).forEach(gs -> groundMeasures.addAll(measures(gs))));
        List<GeneralFigure> generalFigures = new ArrayList<>();
        grounds.forEach(g -> sentences(g).stream().filter(gs -> GENERAL.matcher(gs).find()).forEach(gs -> {
            List<Clause> groundClauses = clauses(gs);
            measures(gs).forEach(gm -> generalFigures.add(
                    new GeneralFigure(gm, conditionsIn(clauseAt(groundClauses, gm.at()).text()))));
        }));
        Set<String> reviewFigures = new HashSet<>();
        sentences(reviewText).forEach(rs -> measures(rs).forEach(m -> reviewFigures.add(m.figure())));

        for (String sentence : sentences(reply)) {
            String s = squash(sentence);
            if (makesAPromise(s) && !groundsSquashed.contains(s.replaceAll("[.!?~]+$", ""))) {
                found.add(new Finding(Kind.COMMITMENT, sentence.strip()));
            }
            List<Clause> clauses = clauses(sentence);
            for (Clause clause : clauses) {
                String c = squash(clause.text());
                boolean restates = clause.restates();
                // B369: per CLAUSE. A restatement may name the attribute the customer described in other words
                // (「무거워요」 → 「무게가 부담되셨군요」); a seller clause still needs the word itself in the review or a ground.
                for (String attribute : ATTRIBUTES) {
                    if (c.contains(attribute) && !reviewSquashed.contains(attribute)
                            && !groundsSquashed.contains(attribute)
                            && !(restates && reviewNames(reviewSquashed, attribute))) {
                        found.add(new Finding(Kind.PRODUCT_FACT, attribute));
                        break;
                    }
                }
                for (Pattern p : STATE) {
                    Matcher m = p.matcher(c);
                    if (m.find() && !(restates && reviewSquashed.contains(m.group()))) {
                        found.add(new Finding(Kind.ORDER_STATE, m.group()));
                        break;
                    }
                }
                boolean thisOrder = THIS_ORDER.matcher(c).find();
                if (thisOrder && !restates && ORDER_VERB.matcher(c).find()) {
                    found.add(new Finding(Kind.ORDER_STATE, clause.text().strip()));
                }
                Matcher when = SCHEDULE.matcher(clause.text());
                if (when.find()) {
                    String word = squash(when.group());
                    boolean ok = restates ? reviewSquashed.contains(word) : !thisOrder && groundsSquashed.contains(word);
                    if (!ok) {
                        found.add(new Finding(Kind.SCHEDULE, when.group()));
                    }
                }
                if (grounds.isEmpty()) {
                    Matcher cause = CAUSE.matcher(clause.text());
                    if (cause.find() && !reviewSquashed.contains(squash(cause.group()))) {
                        found.add(new Finding(Kind.CAUSE, cause.group()));
                    }
                }
            }

            // Figures are bound per SENTENCE (so 「대형 옵션은 너비 30cm, 높이 20cm」 keeps its option on both), and each
            // takes the customer exception only from its own clause.
            for (Measure m : measures(sentence)) {
                Clause at = clauseAt(clauses, m.at());
                boolean restates = at.restates();
                boolean fromReview = restates && reviewFigures.contains(m.figure());
                boolean fromEvidence = m.item() != null && groundMeasures.stream().anyMatch(g ->
                        m.item().equals(g.item()) && m.figure().equals(g.figure())
                                && m.qualifiers().equals(g.qualifiers()));
                // B369: 「보통 1~2일이면 받으실 수 있는데」 — a figure with no item of its own, said as the GENERAL
                // delivery period (a generality word and a receipt verb in its clause, and nothing about this order,
                // no date, no state there) is the item 배송 — and only a ground sentence that states 배송 as a general
                // period, with the same whole figure and options, authorizes it.
                // The ground's own conditions come with it: 「제주 지역은 …」, 「냉장 상품 …」, 「평일 오후 2시 이전 결제 시 …」
                // apply to that case only, so the reply's clause must state exactly the same conditions — none dropped,
                // none swapped (제주 → 수도권, 주말 → 평일), none added.
                if (m.item() == null && generalReceipt(at.text())) {
                    Set<String> said = conditionsIn(at.text());
                    fromEvidence = generalFigures.stream().anyMatch(g -> "배송".equals(g.measure().item())
                            && m.figure().equals(g.measure().figure())
                            && m.qualifiers().equals(g.measure().qualifiers()) && said.equals(g.conditions()));
                }
                if (!fromReview && !fromEvidence) {
                    found.add(new Finding(Kind.FIGURE, (m.item() == null ? "" : m.item() + " ") + m.figure()));
                }
            }

            if (grounds.isEmpty()) {
                Matcher usage = USAGE.matcher(sentence);
                if (usage.find()) {
                    found.add(new Finding(Kind.USAGE, usage.group()));
                } else if (!clauses.get(clauses.size() - 1).restates() && statesAFact(sentence)) {
                    found.add(new Finding(Kind.PRODUCT_FACT, sentence.strip()));
                }
            }
        }
        return List.copyOf(new LinkedHashSet<>(found));
    }

    /** The kinds found, deduplicated, in declaration order. */
    public static Set<Kind> kinds(List<Finding> findings) {
        Set<Kind> out = new java.util.TreeSet<>();
        findings.forEach(f -> out.add(f.kind()));
        return out;
    }

    /** A first-person future/volitional ending that is not the customer's feeling, a wish or a request. */
    private static boolean makesAPromise(String s) {
        Matcher m = WILL.matcher(s);
        while (m.find()) {
            if (m.group().charAt(0) == '겠') {
                String prev = s.substring(0, m.start());
                String throughWill = s.substring(0, m.start() + 1);
                if (prev.endsWith("셨") || prev.endsWith("시")
                        || WILL_EXEMPT.stream().anyMatch(throughWill::endsWith)) {
                    continue;
                }
                return true;
            }
            // ~ㄹ게요 only when the syllable before 게 closes with ㄹ (할게요 · 드릴게요), never 좋게요 · 예쁘게요.
            char syllable = m.group().charAt(0);
            if (closesWithRieul(syllable) && syllable != '실') {
                return true;
            }
        }
        return false;
    }

    private static boolean closesWithRieul(char c) {
        return c >= 0xAC00 && c <= 0xD7A3 && (c - 0xAC00) % 28 == 8;
    }

    /**
     * One figure as a reply or a passage states it: WHAT is measured (the nearest measured-item word before it, else
     * the first after it — never past a neighbouring figure), the whole value with its unit (a range stays one value,
     * 「1~2일」 ≠ 「2일」), and the option names in the same sentence. A figure with no measured item can only be the
     * customer's own, restated.
     */
    record Measure(String item, String figure, Set<String> qualifiers, int at) {
    }

    static final List<String> MEASURED = List.of("너비", "가로", "세로", "높이", "길이", "깊이", "두께", "지름", "직경",
            "둘레", "무게", "중량", "용량", "부피", "보냉", "보온", "온도", "배송", "도착", "출고", "발송", "교환", "반품",
            "환불", "충전", "배터리", "수명", "사이즈", "크기", "가격", "전력", "출력", "수량", "개수", "보증", "유통기한");
    static final List<String> QUALIFIERS = List.of("특대", "대형", "중형", "소형", "미니", "라지", "미디엄", "스몰",
            "대용량", "소용량", "점보", "1인용", "2인용", "싱글", "더블", "퀸", "킹");
    private static final Pattern OPTION_NAME = Pattern.compile("([가-힣A-Za-z0-9]+)\\s*옵션");

    static List<Measure> measures(String sentence) {
        List<Measure> out = new ArrayList<>();
        if (sentence == null) {
            return out;
        }
        Set<String> qualifiers = new java.util.TreeSet<>();
        QUALIFIERS.stream().filter(sentence::contains).forEach(qualifiers::add);
        Matcher option = OPTION_NAME.matcher(sentence);
        while (option.find()) {
            qualifiers.add(option.group(1).replaceAll("(?:은|는|이|가|의)$", ""));
        }
        List<int[]> spans = new ArrayList<>();
        List<String> figures = new ArrayList<>();
        Matcher m = FIGURE.matcher(sentence);
        while (m.find()) {
            spans.add(new int[] {m.start(), m.end()});
            String value = m.group(1).replace(",", "") + (m.group(2) == null ? "" : "~" + m.group(2).replace(",", ""));
            figures.add(value + m.group(3).toLowerCase(Locale.ROOT));
        }
        for (int i = 0; i < spans.size(); i++) {
            int from = i == 0 ? 0 : spans.get(i - 1)[1];
            int to = i + 1 < spans.size() ? spans.get(i + 1)[0] : sentence.length();
            String item = itemIn(sentence.substring(from, spans.get(i)[0]), true);
            if (item == null) {
                item = itemIn(sentence.substring(spans.get(i)[1], to), false);
            }
            out.add(new Measure(item, figures.get(i), Set.copyOf(qualifiers), spans.get(i)[0]));
        }
        return out;
    }

    /** The measured-item word nearest the figure: the LAST one in the text before it, or the FIRST one after it. */
    private static String itemIn(String text, boolean before) {
        String best = null;
        int bestAt = before ? -1 : Integer.MAX_VALUE;
        for (String word : MEASURED) {
            int at = before ? text.lastIndexOf(word) : text.indexOf(word);
            if (at >= 0 && (before ? at > bestAt : at < bestAt)) {
                best = word;
                bestAt = at;
            }
        }
        return best;
    }

    /** One clause of a reply sentence, and whether the customer is its subject. */
    record Clause(String text, int start, boolean restates) {
    }

    /** Cut at commas and at the concessive/contrastive endings 는데 · 은데 · 지만 · 으나. */
    private static final Pattern CLAUSE_CUT = Pattern.compile("(?<=[,，])\\s*|(?<=는데|은데|지만|으나)\\s+");
    private static final Pattern SUBORDINATE_END = Pattern.compile("(?:는데|은데|지만|으나)[,，]?\\s*$");

    /**
     * The customer exception is per CLAUSE: a 「셨」 in one clause never covers a separate clause that asserts a state or
     * a figure. Its one reach is backwards, to a 는데/지만 clause right before an honorific clause — 「배송완료로
     * 떴는데 아직 받지 못하셨군요」 is one restatement — and even there only what the review itself wrote may pass.
     */
    static List<Clause> clauses(String sentence) {
        List<String> parts = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        Matcher cut = CLAUSE_CUT.matcher(sentence);
        int from = 0;
        while (cut.find()) {
            if (cut.end() > from && cut.start() > from) {
                parts.add(sentence.substring(from, cut.end()));
                starts.add(from);
                from = cut.end();
            }
        }
        parts.add(sentence.substring(from));
        starts.add(from);
        boolean[] own = new boolean[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            own[i] = RESTATES.matcher(squash(parts.get(i))).find();
        }
        List<Clause> out = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            boolean restates = own[i] || (i + 1 < parts.size() && own[i + 1]
                    && SUBORDINATE_END.matcher(parts.get(i)).find());
            out.add(new Clause(parts.get(i), starts.get(i), restates));
        }
        return out;
    }

    private static Clause clauseAt(List<Clause> clauses, int at) {
        Clause hit = clauses.get(0);
        for (Clause c : clauses) {
            if (c.start() <= at) {
                hit = c;
            }
        }
        return hit;
    }

    /** A general-period figure in a ground, with the conditions its own clause attaches to it. */
    private record GeneralFigure(Measure measure, Set<String> conditions) {
    }

    /**
     * The case a period applies to: a region, a time of ordering, a kind of product, an explicit condition. A closed
     * list — a condition it does not name is not seen, so a ground with an unlisted condition is read as general.
     */
    private static final Pattern CONDITION = Pattern.compile(
            "제주|도서|산간|수도권|서울|경기|지방|해외|권역|광역시|지역|국내|평일|주말|공휴일|연휴|이전|이후|오전|오후"
                    + "|결제 ?시|주문 ?시|냉장|냉동|신선|대형|설치|주문 ?제작|예약|맞춤|일반 ?(?:상품|제품)|경우|이상|미만");

    static Set<String> conditionsIn(String clause) {
        Set<String> out = new java.util.TreeSet<>();
        Matcher m = CONDITION.matcher(clause == null ? "" : clause);
        while (m.find()) {
            out.add(squash(m.group()));
        }
        return out;
    }

    /** Said as a general rule — never about one order. */
    private static final Pattern GENERAL = Pattern.compile("보통|평균|일반적으로|대개|대체로|통상");
    /** The customer receiving a parcel, said as a possibility. */
    private static final Pattern RECEIPT = Pattern.compile("받으실|받아 ?보실|받아 ?보시|받으시|수령하실|수령하시");

    /**
     * A clause that states the general delivery period: a generality word and a receipt verb, and none of what makes it
     * about this order — its own order, a date, a processing state.
     */
    private static boolean generalReceipt(String clause) {
        String c = squash(clause);
        return GENERAL.matcher(clause).find() && RECEIPT.matcher(clause).find()
                && !THIS_ORDER.matcher(c).find() && !SCHEDULE.matcher(clause).find()
                && STATE.stream().noneMatch(p -> p.matcher(c).find());
    }

    /**
     * The same attribute in the customer's own words, for a restatement only (B369). A small closed family per
     * attribute — the noun and the adjective stems a customer uses for it. An attribute with no family needs its word.
     */
    static final java.util.Map<String, List<String>> FAMILY = java.util.Map.of(
            "무게", List.of("무게", "무거", "무겁", "묵직", "가볍", "가벼"),
            "가볍", List.of("가볍", "가벼"),
            "가벼운", List.of("가볍", "가벼"),
            "사이즈", List.of("사이즈", "크기", "작아", "작네", "작고", "작다", "작게", "커서", "크네", "크고", "크다", "헐렁"),
            "용량", List.of("용량", "양이"),
            "세척", List.of("세척", "씻", "닦", "설거지"),
            "보냉", List.of("보냉", "시원", "차갑", "차가"),
            "보온", List.of("보온", "따뜻", "뜨겁", "뜨거"),
            "튼튼", List.of("튼튼", "약해", "약하", "부러"),
            "내구성", List.of("내구성", "튼튼", "약해", "약하", "부러"));

    private static boolean reviewNames(String reviewSquashed, String attribute) {
        return FAMILY.getOrDefault(attribute, List.of()).stream().anyMatch(reviewSquashed::contains);
    }

    private static boolean statesAFact(String sentence) {
        String s = sentence.strip().replaceAll("[.!?~]+$", "");
        if (!FACT_END.matcher(s).find()) {
            return false;
        }
        String squashed = squash(s);
        return FACT_EXEMPT.stream().noneMatch(squashed::contains);
    }

    private static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        for (String part : text.split("(?<=[.!?~])\\s+|\\n+")) {
            if (!part.isBlank()) {
                out.add(part);
            }
        }
        return out;
    }

    private static String squash(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
