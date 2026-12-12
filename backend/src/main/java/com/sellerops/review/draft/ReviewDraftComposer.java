package com.sellerops.review.draft;

import com.sellerops.agent.llm.AgentDraftGenerator;
import com.sellerops.agent.llm.AgentDraftService;
import com.sellerops.agent.quota.AgentQuotaService;
import com.sellerops.agent.quota.AgentUsageKind;
import com.sellerops.agent.quota.QuotaDecision;
import com.sellerops.attention.reply.ReviewReplyDraftService;
import com.sellerops.attention.reply.ReviewReplyDraft;
import com.sellerops.attention.reply.ReviewReplyTemplateKey;
import com.sellerops.attention.reply.ReviewReplyTemplateService;
import com.sellerops.attention.reply.RuleBasedReviewReplyProvider;
import com.sellerops.attention.reply.ReviewReplyProposalProvider.ReviewReplyContext;
import com.sellerops.attention.reply.dto.ReviewReplyDraftView;
import com.sellerops.inquiry.draft.DraftAuthorKind;
import com.sellerops.inquiry.draft.DraftEvidenceSnippets;
import com.sellerops.inquiry.draft.DraftKnowledgeState;
import com.sellerops.inquiry.draft.InquiryDraftEvidence;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever.ScopedPassage;
import com.sellerops.inquiry.draft.dto.DraftEvidenceView;
import com.sellerops.knowledge.KnowledgeScope;
import com.sellerops.knowledge.candidate.KnowledgeCandidateService;
import com.sellerops.knowledge.RetrievalQuery;
import com.sellerops.product.library.KnowledgeVariantScope;
import com.sellerops.review.Review;
import com.sellerops.review.draft.dto.GeneratedReviewDraftView;
import com.sellerops.review.draft.dto.ReviewKnowledgeGapView;
import com.sellerops.reviewissue.ReviewIssue;
import com.sellerops.reviewissue.ReviewIssueEvidence;
import com.sellerops.reviewissue.ReviewIssueEvidenceRepository;
import com.sellerops.reviewissue.ReviewIssueRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * <b>Grounded Review Drafting v1 — write a public reply from what this seller can actually prove.</b>
 * (2026-09-03)
 *
 * <p>Before this, a review reply draft was a template chosen by a star rating and five keywords. It
 * could not be wrong about a fact, because it stated none; it also could not be useful, because a
 * seller who has written down how their product is installed had no way for that sentence to reach
 * the reply. This composer puts the same three corpora behind a review that already stand behind an
 * inquiry — the product's notes, the company's operating rules, and what this seller has answered
 * before — through the SAME retriever, scorer, absence gate and passage budget
 * ({@link InquiryEvidenceRetriever#retrieveFor}). No second retrieval subsystem exists.
 *
 * <p><b>B368 (2026-12-12) replaced the template floor.</b> With no current evidence the model still writes — from the
 * review's own words only, thanks and empathy (basis {@code THANKS_ONLY}, root's 2026-10-26 decision, ported) — with
 * a 「후기 읽기」 line ({@link ReviewReading}) that names a complaint beside praise or a review too short to answer
 * with more than thanks. With evidence, the model writes inside it as before. Either way the text passes
 * {@link ReviewClaimGuard} and {@link ReviewReplyClaimCheck} before it is saved, and any failure — capability off,
 * quota, no answer, a refused claim — saves NOTHING: the seller's current version stays the head, and the template
 * goes in only when the seller loads it.
 *
 * <p><b>It writes a draft and nothing else.</b> No approval, no submission ref, no execution. The
 * result is one more append-only version on the review, indistinguishable in the approval contract
 * from one the seller typed — except for the provenance stamped on it and the citations recorded
 * beside it.
 */
@Service
public class ReviewDraftComposer {

    /** The operational sentences. None of them says anything about the seller's knowledge. */
    /*
     * B368: a failed press saves NOTHING — the previous version stays the head, and the template is the seller's
     * explicit choice (「기본 문구 불러오기」), never a silent stand-in. So none of these says a draft was prepared.
     */
    static final String CAPABILITY_OFF = "AI 답변 초안 기능이 켜져 있지 않습니다. 초안은 바뀌지 않았습니다.";
    static final String MODEL_FAILED =
            "AI 초안을 만들지 못했습니다. 초안은 바뀌지 않았습니다. 필요하면 기본 문구를 불러와 쓰세요.";
    /**
     * The refusal that only this lane has.
     *
     * <p>It names the class of promise rather than the word, because the word is the seller's
     * business: 「환불」 in a reply is fine when the company's return policy is one of the grounds and
     * wrong when it is not, and the sentence a seller needs is which of those happened.
     */
    static final String UNSUPPORTED_CLAIM_TAIL = " AI 초안을 저장하지 않았습니다. 초안은 바뀌지 않았습니다.";

    /** The refusal, naming the classes found — never the words (B368). */
    static String unsupportedClaim(java.util.Set<ReviewReplyClaimCheck.Kind> kinds) {
        java.util.LinkedHashSet<String> labels = new java.util.LinkedHashSet<>();
        for (ReviewReplyClaimCheck.Kind k : kinds) {
            labels.add(switch (k) {
                case REMEDY -> "교환·환불·보상";
                case SELLER_PROMISE, COMMITMENT -> "판매자 약속";
                case CUSTOMER_ACTION -> "고객에게 자료 요청";
                case FIGURE -> "근거에 없는 수치";
                case ORDER_STATE -> "주문·배송 상태";
                case SCHEDULE -> "날짜·일정";
                case CAUSE -> "원인 추정";
                case PRODUCT_FACT -> "상품 사실";
                case USAGE -> "사용 방법";
            });
        }
        return "근거로 확인되지 않는 " + String.join("·", labels) + " 내용이 들어가" + UNSUPPORTED_CLAIM_TAIL;
    }

    /** The sentences the seller reads above the draft, per basis. */
    static final String BASIS_GROUNDED_NOTE = "판매자가 등록한 근거를 사용해 썼습니다.";
    /**
     * B368 (root decision 2026-10-26, ported): the model wrote with NO evidence — from the review's own words only,
     * thanks and empathy. Its own basis, so it is never shown as 「근거 있음」 nor as 「기본 문구」.
     */
    static final String BASIS_THANKS_ONLY = "THANKS_ONLY";
    /** B369: also said when candidates were found but the reply used none of them — so it names no cause. */
    static final String BASIS_THANKS_ONLY_NOTE = "등록된 근거를 쓰지 않고 리뷰 내용만 참고해 감사와 공감을 썼습니다.";
    static final String BASIS_NONE_NOTE =
            "이 후기에 해당하는 근거를 찾지 못해, 저장된 문구로 안전한 기본 답글만 준비했습니다.";
    /**
     * B366: evidence WAS found, but the model wrote nothing that could be saved (off, quota, failure, or a refused
     * promise), so the template went in. Stored as its own basis: 「GROUNDED」 here put 「근거 있음」 over a sentence no
     * evidence wrote, and 「NO_ANSWER_BASIS」 would say the evidence was missing when it was not.
     */
    static final String BASIS_EVIDENCE_UNUSED = "EVIDENCE_UNUSED";
    static final String BASIS_EVIDENCE_UNUSED_NOTE =
            "근거는 찾았지만 AI 초안을 쓰지 못해, 저장된 기본 문구로 준비했습니다.";

    /**
     * The sentence for a STORED version, read back from what that version recorded.
     *
     * <p><b>Why this is a method and not two literals at the read path</b> (Retrieval Runtime Closure
     * v1 §1): the version already carries {@code answer_basis} and its own citation rows, so the
     * screen can say on a reopen exactly what it said at generation — and it has to be the same
     * sentence, chosen by the same rule, or the two renderings of one fact drift. Before this, the
     * 「근거 있음 / 기본 문구」 line existed only in the session that pressed the button: a reload
     * showed the draft and its citations with nothing saying whether it had been grounded.
     *
     * <p>Null for a version written before the column existed — «not recorded» is a different
     * statement from either basis, and the screen says nothing rather than guessing.
     */
    /**
     * The basis a stored version is SHOWN with — a read-time correction, never a write (B366). Before B366 the template
     * floor after a GROUNDED retrieval was stored as {@code GROUNDED}, with no citations: a version nothing but the
     * template wrote, shown as 「근거 있음」. Exactly that shape — a RULE version stored GROUNDED with no citations —
     * reads as {@link #BASIS_EVIDENCE_UNUSED}. Nothing else is reinterpreted: a SELLER or unrecorded author keeps what
     * it stored, never a guess. The row itself is left exactly as it was written.
     */
    public static String displayBasis(String authorKind, String answerBasis, boolean hasEvidence) {
        if (DraftAuthorKind.RULE.name().equals(authorKind) && "GROUNDED".equals(answerBasis) && !hasEvidence) {
            return BASIS_EVIDENCE_UNUSED;
        }
        return answerBasis;
    }

    /**
     * The complaints a version left unanswered (B369) — for a MODEL version only. A seller's own text is the seller's
     * (no check is added on it); a template is the seller's explicit choice. One rule for the press, the reopen and the
     * approval gate, so the three can never disagree.
     */
    public static List<String> reviewOf(String authorKind, String reviewText, String body) {
        return DraftAuthorKind.MODEL.name().equals(authorKind) ? ReviewComplaintCoverage.missed(reviewText, body)
                : List.of();
    }

    public static String basisNoteOf(String answerBasis, boolean hasEvidence) {
        if (answerBasis == null) {
            return null;
        }
        if (BASIS_EVIDENCE_UNUSED.equals(answerBasis)) {
            return BASIS_EVIDENCE_UNUSED_NOTE;
        }
        if (BASIS_THANKS_ONLY.equals(answerBasis)) {
            return BASIS_THANKS_ONLY_NOTE;
        }
        return "GROUNDED".equals(answerBasis) && hasEvidence ? BASIS_GROUNDED_NOTE : BASIS_NONE_NOTE;
    }

    private final InquiryEvidenceRetriever retriever;
    private final ReviewReplyDraftService drafts;
    private final ReviewDraftEvidenceRepository evidence;
    private final ReviewReplyTemplateService templates;
    private final AgentDraftService model;
    private final AgentQuotaService quota;
    private final DraftEvidenceSnippets snippets;
    private final ReviewIssueEvidenceRepository issueEvidence;
    private final ReviewIssueRepository issues;
    private final KnowledgeCandidateService candidates;
    private com.sellerops.knowledge.spine.KnowledgeSpineService spine;

    /** Production wiring: the review draft reads the Knowledge Spine retrieval the case investigator reads. */
    @org.springframework.beans.factory.annotation.Autowired
    public ReviewDraftComposer(InquiryEvidenceRetriever retriever,
                               com.sellerops.knowledge.spine.KnowledgeSpineService spine,
                               ReviewReplyDraftService drafts, ReviewDraftEvidenceRepository evidence,
                               ReviewReplyTemplateService templates, AgentDraftService model,
                               AgentQuotaService quota, DraftEvidenceSnippets snippets,
                               ReviewIssueEvidenceRepository issueEvidence,
                               ReviewIssueRepository issues, KnowledgeCandidateService candidates) {
        this(retriever, drafts, evidence, templates, model, quota, snippets, issueEvidence, issues, candidates);
        this.spine = spine;
    }

    public ReviewDraftComposer(InquiryEvidenceRetriever retriever, ReviewReplyDraftService drafts,
                               ReviewDraftEvidenceRepository evidence,
                               ReviewReplyTemplateService templates, AgentDraftService model,
                               AgentQuotaService quota, DraftEvidenceSnippets snippets,
                               ReviewIssueEvidenceRepository issueEvidence,
                               ReviewIssueRepository issues, KnowledgeCandidateService candidates) {
        this.retriever = retriever;
        this.drafts = drafts;
        this.evidence = evidence;
        this.templates = templates;
        this.model = model;
        this.quota = quota;
        this.snippets = snippets;
        this.issueEvidence = issueEvidence;
        this.issues = issues;
        this.candidates = candidates;
        this.spine = new com.sellerops.knowledge.spine.KnowledgeSpineService(List.of(), null, null, retriever);
    }

    /**
     * Compose and save one draft version for an already-authorized, already-gated review.
     *
     * <p>The caller owns authorization, the {@code RESPONSE_NEEDED} gate and the approval freeze —
     * the same three checks a hand-typed save goes through, because this produces the same kind of
     * row. A review with a standing approval therefore cannot be regenerated, which is the correct
     * answer: the seller approved an exact sentence, and replacing it silently would unbind it.
     *
     * @param redactedBody the review body AFTER the preview sanitizer — never the raw column
     */
    public GeneratedReviewDraftView compose(UUID orgId, Review review, String redactedBody,
                                            String actor) {
        UUID productId = retriever.namedProduct(orgId, review.getProductId());
        // The review's own words are the question. There is no title and no structured topic: a
        // review states, it does not ask, so the only form of "what is this about" that exists is
        // what the customer wrote. The candidate ladder (TITLE/SUBJECT/FULL) narrows it the same way
        // it narrows a forwarded mail thread.
        RetrievalQuery question = RetrievalQuery.ofCustomer(null, redactedBody);
        InquiryEvidenceRetriever.InquiryEvidence retrieved =
                spine.retrieveForProduct(orgId, productId, question, KnowledgeVariantScope.unresolved()).lanes();

        ReviewReplyTemplateKey key = RuleBasedReviewReplyProvider.keyFor(
                new ReviewReplyContext(orgId, review.getId(), redactedBody, review.getRating()));
        ReviewReplyTemplateService.Resolved template = templates.resolve(orgId, key);

        boolean grounded = retrieved.state() == DraftKnowledgeState.GROUNDED;
        List<ScopedPassage> shown = grounded ? retrieved.passages() : List.of();
        // B368: no evidence is no longer «no model». The model writes from the review's own words — thanks and
        // empathy, nothing the seller would have to know — and every sentence passes the same pre-save check.
        Written written = write(orgId, redactedBody, shown, template.body());
        List<ReviewKnowledgeGapView> gaps =
                fileGaps(orgId, gapsFor(orgId, review, redactedBody, productId, retrieved, key));
        if (written.body() == null) {
            // Nothing is saved: the head the seller already has stays the head. The template is one press away
            // (「기본 문구 불러오기」) and only ever goes in because the seller chose it.
            return new GeneratedReviewDraftView(null, null, null, null, List.of(), gaps, key.category(),
                    template.customized() ? "ORG" : "DEFAULT", written.unavailable(), null, null);
        }
        String body = written.body();
        String authorKind = DraftAuthorKind.MODEL.name();
        String provenanceVersion = model.versionFor(orgId);
        // B369: the candidates are not the citations. Only what the writer cited, verified against what it was shown
        // and drawn on by the reply, is recorded — and decides the basis. A reply that used none is 「리뷰만 참고」.
        List<ScopedPassage> cited = written.kept();
        String basis = cited.isEmpty() ? BASIS_THANKS_ONLY : "GROUNDED";

        int base = drafts.currentVersion(review.getId());
        ReviewReplyDraftView saved = drafts.saveAs(orgId, review.getId(), actor, body, base,
                new ReviewReplyDraftService.Provenance(authorKind, provenanceVersion,
                        retrieved.state().name(), basis, productId));

        // An identical body is not a new version: the save hands back the existing head (B366). That row is what a
        // reopen reads, so the answer is that row — its author, its basis, its own citations — whatever this press
        // computed. Nothing is recorded against it: a regenerated identical MODEL sentence must not gain a second set
        // of citations or swap its first, and a stored SELLER/RULE stamp is never rewritten by a later press.
        List<DraftEvidenceView> views;
        if (saved.version() <= base) {
            Optional<ReviewReplyDraft> head = drafts.version(review.getId(), saved.version());
            authorKind = head.map(ReviewReplyDraft::getAuthorKind).orElse(null);
            String stored = head.map(ReviewReplyDraft::getAnswerBasis).orElse(null);
            views = evidenceFor(orgId, review.getId(), saved.version());
            basis = displayBasis(authorKind, stored, !views.isEmpty());
        } else {
            views = recordEvidence(orgId, review.getId(), saved.version(), cited);
        }
        // §D: the ask also lands in 확인 필요, so a seller who is not on this screen still sees it once
        // and can answer it in the one place all of these collect. Idempotent by the question, so a
        // review drafted five times files one row. Never fails the draft.
        //
        // The filed row's id comes BACK on the gap (Knowledge Gap Continuity v1), so answering the
        // ask here closes exactly that row rather than leaving the seller to meet it again in the
        // inbox — by identity, never by matching what they wrote against what was asked.
        // B369: a saved AI draft that left a complaint unanswered is 「검토 필요」 — by the same rule the reopen and the
        // approval gate apply to the stored head ({@link #reviewOf}).
        List<String> missed = reviewOf(authorKind, redactedBody, saved.body());
        return new GeneratedReviewDraftView(saved, authorKind, basis,
                basisNoteOf(basis, !views.isEmpty()), views,
                gaps, key.category(), template.customized() ? "ORG" : "DEFAULT", null,
                missed.isEmpty() ? null : ReviewComplaintCoverage.NEEDS_REVIEW, ReviewComplaintCoverage.reasonOf(missed));
    }

    /**
     * File each ask in 확인 필요, and hand each gap back the row it became.
     *
     * <p>Best effort: a knowledge inbox must never be able to fail a draft, so a gap whose filing
     * threw is returned unchanged — with no id, which is what the screen reads as 「there is no
     * inbox row to close」 rather than as an error.
     */
    private List<ReviewKnowledgeGapView> fileGaps(UUID orgId, List<ReviewKnowledgeGapView> gaps) {
        if (candidates == null) {
            return gaps;
        }
        List<ReviewKnowledgeGapView> filed = new ArrayList<>(gaps.size());
        for (ReviewKnowledgeGapView gap : gaps) {
            try {
                // Null when this exact ask has already been answered — nothing filed, nothing to close.
                com.sellerops.knowledge.candidate.KnowledgeCandidate row = candidates.noteGap(
                        orgId, gap.scope(),
                        gap.productId() == null ? null : UUID.fromString(gap.productId()),
                        gap.subject(), gap.question());
                filed.add(row == null ? gap : gap.filedAs(row.getId().toString()));
            } catch (RuntimeException e) {
                // Enum-free and content-free: the draft is the seller's answer, and it is already saved.
                filed.add(gap);
            }
        }
        return List.copyOf(filed);
    }

    /**
     * The model's answer, the passages it verifiably stands on (B369), or the reason there is none. A null body means
     * «save nothing» (B368).
     */
    private record Written(String body, List<ScopedPassage> kept, String unavailable) {
        static Written none(String why) {
            return new Written(null, List.of(), why);
        }
    }

    /**
     * Ask the model, then check what it wrote — twice, deterministically, before it can be saved.
     *
     * <p>Every refusal returns a null body, and the caller saves nothing (B368) — before, the template went in
     * silently. The checks are {@link ReviewClaimGuard} (remedy nouns) and {@link ReviewReplyClaimCheck} (promises,
     * order state, dates, figures with their units, cause, usage, product facts). There is no repair pass and no
     * second call: a draft that promised something the seller never agreed to is not improved by asking again.
     */
    private Written write(UUID orgId, String reviewBody, List<ScopedPassage> passages, String voice) {
        if (!model.isEnabledFor(orgId)) {
            return Written.none(CAPABILITY_OFF);
        }
        QuotaDecision decision = quota.consume(orgId, AgentUsageKind.DRAFT, null);
        if (!decision.allowed()) {
            return Written.none(decision.messageKo());
        }
        String reading = ReviewReading.of(reviewBody).promptLine();
        Optional<AgentDraftService.ReviewAnswer> written =
                model.draftReviewReply(orgId, reviewBody, passagesFor(passages), voice, reading);
        if (written.isEmpty() || written.get().comments() == null || written.get().comments().isBlank()) {
            return Written.none(MODEL_FAILED);
        }
        String candidate = written.get().comments();
        // B369: the checks read ONLY the verified citations. A passage the writer did not cite — or cited with a name
        // or a sentence that is not in it, or a past answer — authorizes nothing in the reply.
        ReviewUsedEvidence.Kept kept = ReviewUsedEvidence.kept(passages, written.get().used(), candidate, reviewBody);
        List<String> texts = kept.texts();
        java.util.Set<ReviewReplyClaimCheck.Kind> kinds = new java.util.TreeSet<>();
        ReviewClaimGuard.unsupportedClaims(candidate, texts).forEach(t -> kinds.add(ReviewReplyClaimCheck.Kind.REMEDY));
        kinds.addAll(ReviewReplyClaimCheck.kinds(ReviewReplyClaimCheck.unsupported(candidate, reviewBody, texts)));
        if (!kinds.isEmpty()) {
            return Written.none(unsupportedClaim(kinds));
        }
        return new Written(candidate, kept.passages(), null);
    }

    /** The passages as the model sees them: scope label, heading, text. No ids, no scores. */
    private static List<AgentDraftGenerator.Passage> passagesFor(List<ScopedPassage> passages) {
        return passages.stream()
                .map(p -> new AgentDraftGenerator.Passage(p.scope().labelKo(), p.heading(), p.text()))
                .toList();
    }

    /** Store what this version was written from, and return it as the citation list. */
    private List<DraftEvidenceView> recordEvidence(UUID orgId, UUID reviewId, int version,
                                                   List<ScopedPassage> passages) {
        List<DraftEvidenceView> views = new ArrayList<>();
        int ordinal = 0;
        for (ScopedPassage passage : passages) {
            ReviewDraftEvidence row = new ReviewDraftEvidence();
            row.setOrgId(orgId);
            row.setReviewId(reviewId);
            row.setDraftVersion(version);
            row.setOrdinal(ordinal++);
            row.setKind(InquiryDraftEvidence.kindOf(passage.scope()));
            row.setSourceId(passage.sourceId());
            row.setChunkId(passage.chunkId());
            row.setTitle(passage.heading());
            row.setLocator(passage.locator());
            evidence.save(row);
            views.add(new DraftEvidenceView(InquiryDraftEvidence.kindOf(passage.scope()),
                    passage.scope().labelKo(), passage.heading(), passage.locator(),
                    passage.sourceId(), passage.chunkId(),
                    DraftEvidenceView.snippetOf(passage.text())));
        }
        return List.copyOf(views);
    }

    /**
     * The citations of a stored version, with their excerpts read back from the source documents.
     *
     * <p>Read back rather than stored, for the reason the inquiry lane reads them back: the seller's
     * knowledge screen owns the one copy of every sentence, so a citation cannot drift from the
     * document it points at, and a document the seller has since deleted leaves a citation with no
     * excerpt instead of a quote of something that no longer exists.
     */
    public List<DraftEvidenceView> evidenceFor(UUID orgId, UUID reviewId, int version) {
        return evidence.findByOrgIdAndReviewIdAndDraftVersionOrderByOrdinalAsc(orgId, reviewId, version)
                .stream()
                .map(row -> snippets.viewOf(row.getKind(), row.getSourceId(), row.getChunkId(),
                        row.getTitle(), row.getLocator()))
                .toList();
    }

    /* ─────────────────────────── what is missing, asked as a question ─────────────────────────── */

    /** How much of the customer's own sentence is quoted back when nothing else names the subject. */
    static final int EXCERPT_CHARS = 40;

    /**
     * The gaps, as closed structures. Deterministic; no model is asked what is missing.
     *
     * <p>At most two, because there are two corpora a seller can register into: this product's
     * knowledge and the company's operating rules. The ORG gap is raised only for the one review
     * topic that is unambiguously a company matter — 배송 — because asking a seller to write a
     * shipping policy because a customer complained about packaging would be noise.
     */
    private List<ReviewKnowledgeGapView> gapsFor(UUID orgId, Review review, String redactedBody,
                                                 UUID productId,
                                                 InquiryEvidenceRetriever.InquiryEvidence retrieved,
                                                 ReviewReplyTemplateKey key) {
        boolean hasProductPassage =
                retrieved.passages().stream().anyMatch(p -> p.scope() == KnowledgeScope.PRODUCT);
        boolean hasPolicyPassage =
                retrieved.passages().stream().anyMatch(p -> p.scope() == KnowledgeScope.ORG_OPERATIONS);
        // §E: a retrieval miss is not by itself a reason to ask the seller for a standard. 「좋아요 아주
        // 만족합니다」 needs no factual basis, and asking for one reads as «your library is deficient
        // because a customer was happy». The need is decided by whether an ANSWER WAS OWED.
        //
        // The grounded flag is «did ANY lane answer it», not «did the product lane». Observed live
        // 2026-09-03: 「배송이 너무 느려서 실망했습니다」 was answered from the company's own shipping
        // policy and the same screen then asked whether a PRODUCT standard existed for it — a
        // grounded draft asking for the facts it had just used, about the wrong corpus.
        ReviewKnowledgeNeed need = ReviewKnowledgeNeed.of(hasProductPassage || hasPolicyPassage,
                productId != null, review.getRating(),
                issueTitleFor(orgId, review.getId()) != null,
                com.sellerops.knowledge.QuestionShape.asks(redactedBody));
        List<ReviewKnowledgeGapView> gaps = new ArrayList<>();
        Subject subject = subjectFor(orgId, review, redactedBody);
        if (need.asks() && productId != null && !hasProductPassage) {
            gaps.add(new ReviewKnowledgeGapView("PRODUCT", subject.text(), subject.kind(),
                    "'" + subject.text() + "'에 대해 고객에게 안내하는 공식 기준이 있나요? "
                            + "이 상품에 저장된 지식에서 찾지 못했습니다.",
                    productId.toString(), null));
        }
        // The ONE topic use of the template key, and it is a legitimate one: 「배송」 is a company
        // matter whether the customer praised the delivery or complained about it, so a keyword that
        // detects the topic without the polarity is exactly the right signal for «do you have a
        // shipping standard written down?». It is unreachable at ★4+, where POSITIVE wins.
        if (key == ReviewReplyTemplateKey.DELIVERY && !hasPolicyPassage) {
            gaps.add(new ReviewKnowledgeGapView("ORG", "배송", "TOPIC",
                    "배송에 대해 고객에게 안내하는 회사 기준이 있나요? 저장된 운영 정책에서 찾지 못했습니다.",
                    null, null));
        }
        return List.copyOf(gaps);
    }

    /** What the ask is about, and which of the three shipped signals named it. */
    private record Subject(String text, String kind) {
    }

    /**
     * <b>Two tiers, and the template key is not one of them.</b>
     *
     * <p>The tempting third tier is the matched {@link ReviewReplyTemplateKey}'s name — but those
     * names describe a KIND OF REVIEW (「불량 · 파손 리뷰」), not a subject a seller could write a
     * standard about, and turning one into a second Korean noun would be inventing a vocabulary the
     * seller has never seen. So: the repeated issue this review is recorded evidence for, or the
     * customer's own words. Both are things the seller has already read on their own screens.
     */
    private Subject subjectFor(UUID orgId, Review review, String redactedBody) {
        String issue = issueTitleFor(orgId, review.getId());
        return issue != null ? new Subject(issue, "ISSUE")
                : new Subject(excerpt(redactedBody), "REVIEW_TEXT");
    }

    /** The title of a repeated issue this exact review is recorded evidence for, or null. */
    private String issueTitleFor(UUID orgId, UUID reviewId) {
        try {
            List<ReviewIssueEvidence> rows = issueEvidence.findByOrgIdAndReviewId(orgId, reviewId);
            for (ReviewIssueEvidence row : rows) {
                Optional<ReviewIssue> issue = issues.findById(row.getIssueId());
                if (issue.isPresent() && !issue.get().isDismissed()) {
                    return issue.get().getTitle();
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** The customer's own opening words, bounded. Quoted, never interpreted. */
    static String excerpt(String body) {
        if (body == null) {
            return "";
        }
        String flat = body.replaceAll("\\s+", " ").strip();
        return flat.length() <= EXCERPT_CHARS ? flat : flat.substring(0, EXCERPT_CHARS) + "…";
    }
}
