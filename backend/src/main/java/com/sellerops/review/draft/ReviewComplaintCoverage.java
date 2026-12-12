package com.sellerops.review.draft;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Did a generated reply answer every complaint the customer made?</b> (B369, 2026-12-12)
 *
 * <p>The claim check ({@link ReviewReplyClaimCheck}) decides what a reply may NOT say. This decides what it left out: a
 * ★5 「배송은 빨랐는데 뚜껑이 잘 안 닫혀서 물이 새요」 answered with 「빨리 받으셨다니 기쁩니다」 says nothing false and still
 * ignores the one thing the customer needed answered. Such a draft is saved — it is safe — but marked 「검토 필요」: it
 * cannot be approved as it stands, and the seller fixes it. It runs only on text that already passed the claim check,
 * and it never lets anything through that check refused.
 *
 * <p><b>What is a complaint.</b> Each part of the review that carries a reservation word ({@link ReviewReading}'s cut and
 * word list — the drafting lane's own copy of root's triage words), split again at 「~고」 · 「~며」 so 「세척이 불편하고
 * 뚜껑에서 냄새가 나요」 is two. A reservation word that is itself denied (「흠잡을 데 없이」, 「불만 없어요」) is praise.
 *
 * <p><b>What answers one.</b> A clause of the reply that names the complaint's topic — a word of a small closed family
 * ({@link #FAMILIES}: 「물이 새요」 ↔ 「누수」, 「무거워요」 ↔ 「무게」) or a noun the customer used (「손잡이가」 → 손잡이) —
 * and acknowledges it (sorry, discomfort, empathy: 죄송 · 불편 · 속상 · ~셨겠 · ~셨군요 …) without denying it
 * (다행 · 만족 · 문제없 · 괜찮 …). A general apology (「불편을 드려 죄송합니다」) names no topic and answers nothing.
 *
 * <p>Closed lists: a topic named only in words this class does not know is not seen as answered, and the draft is
 * marked for review — the conservative side, because the cost is one edit and the other side is a public reply that
 * ignores the complaint. Pure; no I/O, no model. The rating is never read.
 */
public final class ReviewComplaintCoverage {

    /** The marked state's name, as the screen and the API carry it. */
    public static final String NEEDS_REVIEW = "NEEDS_REVIEW";

    /** At most this many complaint parts are named back in the reason. */
    static final int NAMED = 3;

    private static final Pattern SUB_CUT = Pattern.compile("(?<=고|며)[,\\s]+");
    /** A reservation word the customer denied: no flaw, no complaint. */
    private static final Pattern DENIED_RESERVATION = Pattern.compile(
            "(?:흠잡을 ?곳|나무랄 ?곳|흠집|흠|불만|문제|단점|아쉬운 ?점|하자|불량|고장|파손|오류|이상|끊김|누락|기스|얼룩|찍힘|잡음"
                    + "|소음|냄새|누수|오작동|변색|트러블|버벅임)(?:이|가|은|는|도)? ?(?:하나도 |전혀 |딱히 |별로 |거의 )?"
                    + "없(?:이|고|어|었|는|음|다|네|던|더)?");
    /** 「흠잡을 데 없이」: the cut splits at 「데」, so the place-word is read as 「곳」 before cutting (B369/B370). */
    private static final Pattern PLACE_DE = Pattern.compile("(흠잡을|나무랄) ?데");

    /**
     * B370 — negation scope. A flaw verb under negation is the flaw's absence, not a complaint: 「새지 않아요」 · 「안 새요」 ·
     * 「끊기지 않고」 · 「뜨겁지 않아요」. Negation of anything ELSE stays a complaint (「안 켜져요」 · 「잘 안 눌려요」 · 「닫히지
     * 않아요」), and so does a negated denial (「문제 없이 쓰진 못했어요」 — the denial is removed, the 「못」 remains).
     */
    private static final String FLAW_VERB =
            "(?:새|샌|끊기|끊어지|고장 ?나|깨지|부서지|벗겨지|찢어지|뜯어지|뜯기|구겨지|녹슬|뜨겁|뜨거워지|흔들리|늘어나|냄새 ?나|번지|뭉치|들뜨"
                    + "|휘|아프|아파|따갑|따가|가렵|가려|무겁|무거|비싸|느리|느려|시끄럽|시끄러|헐겁|헐거|미끄럽|미끄러|끈적이|끈적거리|흐르)";
    private static final Pattern NEGATED_FLAW = Pattern.compile(
            FLAW_VERB + "(?:지|진|지도|지는) ?(?:않|안 )[가-힣]*|안 ?" + FLAW_VERB + "[가-힣]*");
    /**
     * B371 — subjects that bind a verb to its failing sense. 「나가」 fails for power, a screen or a light (「전원이 나가요」,
     * not 「밖에 나가서」); 「터지」 fails for a container (「포장이 터져서」, not 「와이파이가 잘 터져요」). Closed classes of
     * nouns, never a product name.
     */
    private static final String LOSS_NOUN = "(?:전원|불빛|불|화면|조명|램프|신호|전기|액정|모니터|디스플레이)";
    private static final String CONTAINER = "(?:포장재|겉포장|속포장|포장|봉지|봉투|파우치|상자|박스|비닐|용기|팩|병|캔|지퍼)";
    private static final String SUBJECT = "(?:이|가|도|은|는|까지)? (?:\\S+ ){0,2}?";
    private static final Pattern LOSS = Pattern.compile(LOSS_NOUN + SUBJECT + "나가|" + LOSS_NOUN + SUBJECT + "나갔|"
            + LOSS_NOUN + SUBJECT + "나감");
    private static final Pattern NEGATED_LOSS = Pattern.compile(
            LOSS_NOUN + SUBJECT + "(?:안 ?나가[가-힣]*|나가지 ?(?:는 |도 )?않[가-힣]*)");
    /** A container that burst, or anything torn, ripped open or crushed on its own — the passive, not the customer's act. */
    private static final Pattern DAMAGE = Pattern.compile(CONTAINER + SUBJECT + "(?:터지|터져|터졌|터진|터짐)"
            + "|(?:^|\\s)(?:찢어지|찢어져|찢어졌|찢어진|찢겨|찢긴|찢겼|뜯어지|뜯어져|뜯어졌|뜯어진|뜯겨|뜯긴|뜯겼|구겨지|구겨져"
            + "|구겨졌|구겨진|벌어져|벌어졌|벌어진)");
    private static final Pattern NEGATED_DAMAGE = Pattern.compile(
            CONTAINER + SUBJECT + "(?:안 ?터[가-힣]*|터지지 ?(?:는 |도 )?않[가-힣]*)");
    /** The customer opening it on purpose: an object, then an active 찢/뜯 (「봉지를 찢어서」 · 「포장을 뜯자마자」). */
    private static final Pattern INTENDED_OPEN = Pattern.compile(
            "[가-힣]+(?:을|를) (?:\\S+ )?(?:찢|뜯)(?:어서|고|자마자|자|어 ?보|어 ?먹)[가-힣]*");
    /**
     * A stop is the design working only in a completion, timer or set-time context (「30분이 지나면」 · 「시간이 다 되면」 ·
     * 「다 끓으면」 · 「충전이 끝나면」 · 「타이머를 맞춰 두면」) — a bare condition is not one (「켜면 바로 꺼져요」 · 「꽂으면
     * 꺼져요」 · 「누르면 멈춰요」), and a stop mid-use or by itself never is (「쓰다가」 · 「중간에」 · 「저절로」).
     */
    private static final Pattern INTENDED_CONTEXT = Pattern.compile(
            "시간이 ?(?:다 )?되면|다 되면|끝나면|끝나고 ?나면|완료되면|끓으면|마르면|다 차면|지나면|경과하면|충전되면|데워지면"
                    + "|타이머|예약|설정한 ?시간|설정 ?시간|자동 ?종료|자동 ?꺼짐|그 시간에");
    private static final Pattern STOP_WORD = Pattern.compile(
            "(?:꺼지|꺼져|꺼졌|꺼짐|꺼집|멈추|멈춰|멈췄|멈춤|멈춥)[가-힣]*");
    private static final Pattern UNINTENDED = Pattern.compile(
            "중간에|도중에|쓰다가|하다가|쓰다 ?보면|쓰는 ?중|갑자기|자꾸|계속|저절로|혼자|수시로|멋대로|만 ?하면|기만 ?해도|툭하면"
                    + "|바로 꺼|바로 멈|자마자"
                    // A stop that does not happen is never the design working (「타이머를 맞춰도 안 꺼져요」).
                    + "|안 ?꺼|안 ?멈|(?:꺼지|멈추)지 ?(?:는 |도 )?않");
    /**
     * A stop or switch-off negated under 「never」 is the absence of a failure (「한 번도 꺼지지 않았어요」); without it, a
     * stop that does not happen is a failure (「타이머를 맞춰도 안 꺼져요」) — stopping is sometimes the job.
     */
    private static final Pattern NEVER_STOPPED = Pattern.compile(
            "(?:한 ?번도|하나도|전혀|아직|지금까지|여태) (?:\\S+ )?(?:안 ?(?:꺼|멈)[가-힣]*|(?:꺼지|멈추)지 ?(?:는 |도 )?않[가-힣]*)");
    /**
     * The summary double negative: a generic denial, then a use verb that did not happen (「문제 없이 쓰진 못했어요」 ·
     * 「문제없이 쓸 수는 없었어요」). It is a complaint with no topic of its own — answered by any acknowledgement, while the
     * concrete complaints beside it still need theirs.
     */
    private static final Pattern SUMMARY = Pattern.compile(
            "(?:문제|탈|불편|지장|무리)(?:이|가|은|는|도)? ?(?:하나도 |전혀 |딱히 |별로 |거의 )?없(?:이|게) (?:\\S+ )?"
                    + "(?:쓰|써|쓸|사용|입|신|먹|바르|발라|이용|들)[가-힣]* ?(?:못|수 ?(?:가|는|도)? ?없)");
    /** A negated predicate that remains after the negated flaws are removed: something that should work, does not. */
    private static final Pattern NEGATED = Pattern.compile("(?:^|\\s)안 [가-힣]|않|못|수 ?(?:가|는|도)? ?없|없었");
    /** A function that cut out, stopped or switched itself off — the stem at a word's start (끊겨요 · 멈췄어요 · 꺼짐). */
    private static final Pattern FAILS = Pattern.compile(
            "(?:^|\\s)(?:끊기|끊겨|끊겼|끊어지|끊어져|끊어졌|끊김|멈추|멈춰|멈췄|멈춤|꺼지|꺼져|꺼졌|꺼짐|먹통|튕기|튕겨|튕겼"
                    + "|오작동|방전|버벅|먹히지|인식이 ?안|연결이 ?안)");
    /**
     * Too much of a physical quality (「너무 뜨거워요」 · 「열이 너무 많이 나요」 · 「지나치게 밝아요」): an excess word before a
     * heat, cold, light or strength predicate, or heat given off.
     */
    private static final Pattern EXCESS = Pattern.compile(
            "(?:너무|지나치게|과하게|과도하게|심하게|엄청) ?(?:많이 )?(?:뜨거|뜨겁|차가|차갑|밝|눈부|강하|강해|세요|세서|세게|맵|매워|자극"
                    + "|따가|화끈|열이)|열이 ?(?:너무 |많이 |엄청 |좀 |심하게 )*나");

    /** Topic families: the words a customer and a reply use for the same problem. Closed, deliberately small. */
    static final Map<String, List<String>> FAMILIES = Map.ofEntries(
            Map.entry("무게", List.of("무게", "무거", "무겁", "묵직")),
            Map.entry("크기", List.of("사이즈", "크기", "작아", "작네", "작고", "작게", "작다", "커서", "크네", "크고", "크게", "헐렁")),
            Map.entry("누수", List.of("새요", "새서", "새네", "샌다", "새는", "새고", "새어", "샜", "새지", "누수", "물샘")),
            Map.entry("뚜껑", List.of("뚜껑", "마개", "닫히", "닫혀", "닫기", "잠기", "잠겨", "잠그")),
            Map.entry("세척", List.of("세척", "씻", "닦", "설거지")),
            Map.entry("지연", List.of("늦", "느려", "느리", "지연", "오래", "일주일", "걸렸", "걸려", "기다리",
                    // B371: the same slowness in a reply's words.
                    "더디", "더딘", "더뎌", "속도")),
            Map.entry("냄새", List.of("냄새", "악취", "향이", "향은", "향도", "비린", "비려")),
            Map.entry("파손", List.of("파손", "깨져", "깨졌", "깨진", "깨짐", "금이", "찌그러", "흠집", "기스", "찍힘", "긁힘",
                    // B371: burst, torn, ripped open.
                    "터져", "터졌", "터진", "터짐", "찢어", "찢겨", "찢긴", "뜯겨", "뜯긴", "뜯어져", "뜯어진", "구겨")),
            // One round of general synonym groups (B369 coverage round): the words a review and a reply use for one thing.
            Map.entry("소리", List.of("소리", "소음", "시끄러", "시끄럽", "윙윙", "삐걱")),
            Map.entry("색", List.of("색상", "색깔", "색이", "색은", "색도", "컬러", "변색")),
            Map.entry("양", List.of("양이", "양은", "양도", "양을", "용량", "적어", "적게", "적은", "모자라", "부족")),
            Map.entry("맛", List.of("맛이", "맛은", "맛도", "간이", "간은", "짜게", "짜서", "짜다", "짠맛", "싱거", "싱겁", "달아", "달게")),
            Map.entry("가격", List.of("가격", "값이", "값은", "값에", "비싸", "비용")),
            Map.entry("길이", List.of("길이", "짧", "길어", "길게")),
            Map.entry("두께", List.of("두께", "얇", "두꺼", "두껍")),
            Map.entry("표면", List.of("코팅", "도장", "벗겨", "까져", "까졌", "칠이", "표면")),
            Map.entry("마감", List.of("마감", "마무리", "바느질", "실밥", "올이")),
            Map.entry("포장", List.of("포장", "박스", "상자")),
            // B370: a function that fails and a surface that overheats, in the words a review and a reply use.
            Map.entry("작동", List.of("작동", "켜지", "켜져", "켜짐", "켜졌", "전원", "먹통", "고장", "멈추", "멈춰", "멈췄", "멈춤",
                    "꺼지", "꺼져", "꺼졌", "꺼짐", "들어오", "들어와", "오작동", "방전")),
            Map.entry("끊김", List.of("끊기", "끊겨", "끊겼", "끊어", "끊김", "연결")),
            Map.entry("발열", List.of("뜨거", "뜨겁", "발열", "열이", "화끈", "데일", "데었")));

    private static final Pattern ACK = Pattern.compile(
            "불편|죄송|아쉬|아쉽|속상|번거|사과|걱정|답답|실망|힘드|힘들|셨겠|셨군|부담|송구|안타깝|유감");
    private static final Pattern DENIAL = Pattern.compile(
            "다행|기쁘|기쁩|기뻐|만족|문제 ?없|문제가 ?없|괜찮|좋으셨|마음에 ?드셨|마음에 ?드신");
    /** B371: an acknowledgement word under negation reassures, it does not acknowledge (「불편 없이 받아보시게」). */
    private static final Pattern NEGATED_ACK = Pattern.compile(
            "(?:불편|걱정|번거|부담|불만|문제)(?:함|이|가|은|는|도|하실 ?일|하시는 ?일|하지|하실)? ?(?:하나도 |전혀 )?"
                    + "(?:없|않|마시|마세요|마십)[가-힣]*");
    /**
     * Families that name a thing rather than what went wrong with it. A reply clause that names only the thing (「포장을
     * 뜯기 번거로우셨겠어요」 · 「포장 상자가 커서」 for 「포장이 터져서」) answers some other complaint — see
     * {@link #defectTopicsOf}.
     */
    static final Set<String> OBJECT_FAMILIES = Set.of("포장", "뚜껑", "세척", "색", "맛", "가격");
    /** A noun the customer used, before its particle. */
    private static final Pattern NOUN = Pattern.compile(
            "^([가-힣]{2,}?)(?:이나|에서|까지|이랑|랑|하고|이|가|은|는|을|를|에|도|만|과|와)$");
    private static final Set<String> NOT_A_TOPIC = Set.of("제품", "상품", "생각", "이거", "이건", "그냥", "정말", "너무",
            "조금", "약간", "진짜", "처음", "다음", "이번", "전체", "부분", "사용", "구매", "주문",
            // A word every complaint and every apology carries names no topic (「불편을 드려 죄송합니다」 answers nothing).
            "불편", "별로", "아쉽", "아쉬", "실망", "불만", "문제", "생각보다", "그런데", "근데", "하지만", "다만",
            // B370: adverbs of frequency and degree, and the negation itself, name no topic.
            "자꾸", "계속", "금방", "갑자기", "가끔", "자주", "전혀", "거의", "완전", "엄청", "많이", "지나치",
            "없었", "없어", "없이", "못했", "못하", "않아", "않았", "않고", "않네", "만에");

    /**
     * A part that only says what the customer expected or feared BEFORE (「걱정했는데」 · 「별로 기대 안 했는데」 ·
     * 「반신반의했지만」) — the cut keeps its concessive ending — is not a complaint: what follows it is the verdict.
     */
    private static final Pattern PRIOR = Pattern.compile("기대|걱정|의심|반신반의|우려|긴가민가|망설");
    private static final Pattern CONCESSIVE_END = Pattern.compile("(?:는데|은데|ㄴ데|데|지만|만)\\s*$");

    /**
     * Endings stripped off a predicate to reach its stem, longest first (작아요 · 작네요 · 작아서 · 작게 → 작). One rule
     * for every form, so the stem list below never has to list a conjugation.
     */
    private static final Pattern ENDING = Pattern.compile(
            "(?:았어요|었어요|였어요|습니다|아요|어요|여요|네요|아서|어서|군요|다|고|음|요|게|서|네)$");
    /**
     * Stems of predicates that state a flaw on their own (「끈이 짧아요」 · 「너무 짜요」 · 「소음이 심해요」), matched
     * against a word's stem whole — 「작동이」 is not 「작」, 「진짜」 is not 「짜」.
     */
    static final Set<String> FLAW_STEMS = Set.of("작", "적", "짧", "얇", "짜", "커", "좁", "느려", "느리", "심해", "심하",
            "시끄러워", "시끄럽", "어려워", "어렵", "딱딱해", "딱딱하", "질겨", "질기", "싱거워", "싱겁", "흐려", "흐리",
            "어두워", "어둡", "미끄러워", "미끄럽", "끈적해", "끈적거려", "눅눅해", "비려", "비리", "거칠어", "거칠",
            "무거워", "무겁", "헐렁해", "빡빡해", "뻑뻑해", "아파", "따가워", "따갑", "가려워", "가렵", "불편해", "불편하");
    /** A flaw-word clause that ends in praise reads as a reason to like it (「작아서 들고 다니기 좋아요」). */
    private static final Pattern PRAISE_END = Pattern.compile(
            "(?:좋|편해|편하|딱이|딱 좋|만족|예뻐|예쁘|괜찮|맛있|귀여|가벼워|가볍|쉬워|쉽|간편|든든|튼튼|최고|추천)[가-힣]*\\s*$");

    private ReviewComplaintCoverage() {
    }

    /** The complaint parts of the review the reply did not answer; empty when it answered them all (or there were none). */
    public static List<String> missed(String review, String reply) {
        List<String> missed = new ArrayList<>();
        String r = reply == null ? "" : reply;
        List<String> replyClauses = new ArrayList<>();
        for (String sentence : r.split("(?<=[.!?~])\\s+|\\n+")) {
            if (!sentence.isBlank()) {
                ReviewReplyClaimCheck.clauses(sentence).forEach(c -> replyClauses.add(c.text()));
            }
        }
        List<String> acknowledging = replyClauses.stream().filter(ReviewComplaintCoverage::acknowledges).toList();
        for (Part part : parts(review)) {
            if (!part.complaint()) {
                continue;
            }
            boolean answered;
            if (part.summary()) {
                answered = !acknowledging.isEmpty();
            } else {
                Set<String> topics = topicsOf(part.text());
                Set<String> defects = defectFamiliesOf(part.text());
                Set<String> defectWords = defectTopicsOf(part.text(), defects);
                answered = acknowledging.stream().anyMatch(c -> names(c, topics)
                        && (defects.isEmpty() || names(c, defectWords)));
            }
            if (!answered && !missed.contains(part.text())) {
                missed.add(part.text());
            }
        }
        return List.copyOf(missed);
    }

    /** A reply clause that acknowledges and does not deny; an acknowledgement word under negation does not count. */
    private static boolean acknowledges(String clause) {
        String c = squash(NEGATED_ACK.matcher(clause).replaceAll(" "));
        return ACK.matcher(c).find() && !DENIAL.matcher(c).find();
    }

    /** The defect families (not {@link #OBJECT_FAMILIES}) a text names. */
    static Set<String> defectFamiliesOf(String text) {
        String c = squash(text);
        Set<String> out = new LinkedHashSet<>();
        FAMILIES.forEach((name, words) -> {
            if (!OBJECT_FAMILIES.contains(name) && words.stream().anyMatch(c::contains)) {
                out.add(name);
            }
        });
        return out;
    }

    /**
     * B371: when the complaint names a defect (a non-object family), a clause that names only the thing it happened to
     * answers nothing — 「포장을 뜯기 번거로우셨겠어요」 for 「포장이 터졌어요」. It must name the defect: a word of the
     * defect's family, or the customer's own predicate (its stem, or a flaw stem). Where the complaint names no defect
     * family (「버튼이 뻑뻑해요」), the topic rule alone applies, as before.
     */
    static Set<String> defectTopicsOf(String complaint, Set<String> defects) {
        Set<String> out = new LinkedHashSet<>();
        for (String d : defects) {
            FAMILIES.get(d).forEach(w -> out.add(squash(w)));
        }
        for (String token : complaint.split("[\\s,.!?~]+")) {
            if (NOUN.matcher(token).find()) {
                continue;
            }
            String stem = stemOf(token);
            if (stem.length() >= 2 && !NOT_A_TOPIC.contains(stem) && NOT_A_TOPIC.stream().noneMatch(stem::startsWith)) {
                out.add(stem.substring(0, 2));
            }
        }
        out.addAll(flawStemsOf(complaint));
        return out;
    }

    /** The sentence the seller reads beside a marked draft. Quotes only the customer's own words. */
    public static String reasonOf(List<String> missed) {
        if (missed == null || missed.isEmpty()) {
            return null;
        }
        List<String> named = missed.subList(0, Math.min(NAMED, missed.size()));
        return "후기의 불편한 점 " + String.join(" · ", named.stream().map(c -> "「" + c + "」").toList())
                + (missed.size() > NAMED ? " 외 " + (missed.size() - NAMED) + "건" : "")
                + "을 답글이 다루지 않았습니다. 고쳐 저장한 뒤 승인할 수 있습니다.";
    }

    /**
     * One part of the review as the customer wrote it, and how it reads: a complaint or not, a summary complaint (no topic
     * of its own), or only an earlier expectation. B371: this is THE reading — the draft prompt's 「후기 읽기」
     * ({@link ReviewReading}) and the save/approval check both take their complaint parts from here.
     */
    record Part(String text, boolean complaint, boolean summary, boolean prior) {
    }

    /** Every part of the review at least {@link ReviewReading#MIN_CHARS} long, in order. */
    static List<Part> parts(String review) {
        List<Part> out = new ArrayList<>();
        if (review == null || review.isBlank()) {
            return out;
        }
        // 「흠잡을 데 없이」: the cut splits at 「데」, so the place-word is read as 「곳」 first. The clause is QUOTED as the
        // customer wrote it and READ with its denials, negated flaws, intended acts and intended stops taken out.
        String placed = PLACE_DE.matcher(review).replaceAll("$1 곳");
        for (String part : ReviewReading.CUT.split(placed)) {
            for (String sub : SUB_CUT.split(part)) {
                String clause = sub.replaceAll("\\s+", " ").strip();
                if (clause.length() < ReviewReading.MIN_CHARS) {
                    continue;
                }
                if (PRIOR.matcher(clause).find() && CONCESSIVE_END.matcher(clause).find()) {
                    out.add(new Part(clause, false, false, true));
                    continue;
                }
                out.add(new Part(clause, isComplaint(clause), SUMMARY.matcher(clause).find(), false));
            }
        }
        return out;
    }

    private static boolean isComplaint(String clause) {
        if (SUMMARY.matcher(clause).find()) {
            return true;
        }
        String read = NEVER_STOPPED.matcher(clause).replaceAll(" ");
        read = NEGATED_LOSS.matcher(read).replaceAll(" ");
        read = NEGATED_DAMAGE.matcher(read).replaceAll(" ");
        read = INTENDED_OPEN.matcher(read).replaceAll(" ");
        if (INTENDED_CONTEXT.matcher(read).find() && !UNINTENDED.matcher(read).find()) {
            read = STOP_WORD.matcher(read).replaceAll(" ");
        }
        read = NEGATED_FLAW.matcher(DENIED_RESERVATION.matcher(read).replaceAll(" ")).replaceAll(" ")
                .replaceAll("\\s+", " ").strip();
        boolean worded = ReviewReading.PROBLEM_WORDS.stream().anyMatch(read::contains);
        boolean structural = (!flawStemsOf(read).isEmpty() || FAILS.matcher(read).find() || LOSS.matcher(read).find()
                || DAMAGE.matcher(read).find() || EXCESS.matcher(read).find() || NEGATED.matcher(read).find())
                && !PRAISE_END.matcher(read).find();
        return worded || structural;
    }

    /** Every complaint part, uncapped — the list the draft prompt quotes and the check holds the reply to (B371). */
    static List<String> complaints(String review) {
        Set<String> out = new LinkedHashSet<>();
        for (Part p : parts(review)) {
            if (p.complaint()) {
                out.add(p.text());
            }
        }
        return List.copyOf(out);
    }

    /** The words a reply could name this complaint by: its families' words and the customer's own nouns. */
    static Set<String> topicsOf(String complaint) {
        Set<String> topics = new LinkedHashSet<>();
        String c = squash(complaint);
        for (List<String> family : FAMILIES.values()) {
            if (family.stream().anyMatch(c::contains)) {
                family.forEach(w -> topics.add(squash(w)));
            }
        }
        for (String token : complaint.split("[\\s,.!?~]+")) {
            Matcher noun = NOUN.matcher(token);
            if (noun.find() && !NOT_A_TOPIC.contains(noun.group(1))) {
                topics.add(noun.group(1));
            }
            // The predicate's own stem, two letters or more (벗겨졌어요 → 벗겨졌 → 벗겨, 어려웠어요 → 어려웠 → 어려).
            String stem = stemOf(token);
            if (stem.length() >= 2 && !NOT_A_TOPIC.contains(stem) && NOT_A_TOPIC.stream().noneMatch(stem::startsWith)) {
                topics.add(stem.substring(0, 2));
            }
        }
        topics.addAll(flawStemsOf(complaint));
        return topics;
    }

    /** The flaw stems the text states (see {@link #FLAW_STEMS}). */
    static Set<String> flawStemsOf(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String token : text.split("[\\s,.!?~]+")) {
            String stem = stemOf(token);
            if (FLAW_STEMS.contains(stem)) {
                out.add(stem);
            }
        }
        return out;
    }

    private static String stemOf(String token) {
        String t = token.replaceAll("[^가-힣]", "");
        return ENDING.matcher(t).replaceFirst("");
    }

    /** Whether a reply clause names a topic: a word of two letters or more anywhere, a one-letter stem only as a word's stem. */
    private static boolean names(String clause, Set<String> topics) {
        String squashed = squash(clause);
        for (String topic : topics) {
            if (topic.length() >= 2 || !FLAW_STEMS.contains(topic) || "짧".equals(topic) || "얇".equals(topic)) {
                if (squashed.contains(topic)) {
                    return true;
                }
                continue;
            }
            for (String token : clause.split("[\\s,.!?~]+")) {
                String t = token.replaceAll("[^가-힣]", "");
                if (t.equals(topic) || stemOf(t).equals(topic)
                        || (t.startsWith(topic) && t.substring(1).matches("(?:아|어|게|은|던|다|네|서|고|음|았|었)[가-힣]*"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "");
    }
}
