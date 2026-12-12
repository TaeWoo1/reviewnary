package com.sellerops.review.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sellerops.agent.llm.AgentDraftService;
import com.sellerops.agent.quota.AgentQuotaService;
import com.sellerops.agent.quota.AgentUsageKind;
import com.sellerops.agent.quota.QuotaDecision;
import com.sellerops.attention.reply.ReviewReplyDraftService;
import com.sellerops.attention.reply.ReviewReplyTemplateKey;
import com.sellerops.attention.reply.ReviewReplyTemplateService;
import com.sellerops.attention.reply.dto.ReviewReplyDraftView;
import com.sellerops.inquiry.draft.DraftEvidenceSnippets;
import com.sellerops.inquiry.draft.DraftKnowledgeState;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever.InquiryEvidence;
import com.sellerops.inquiry.draft.InquiryEvidenceRetriever.ScopedPassage;
import com.sellerops.knowledge.KnowledgeScope;
import com.sellerops.review.Review;
import com.sellerops.review.draft.dto.GeneratedReviewDraftView;
import com.sellerops.reviewissue.ReviewIssue;
import com.sellerops.reviewissue.ReviewIssueEvidence;
import com.sellerops.reviewissue.ReviewIssueEvidenceRepository;
import com.sellerops.reviewissue.ReviewIssueRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Grounded Review Drafting v1 — the four decisions this composer makes, and the one it refuses to.
 *
 * <p>The model, the retrieval and the storage are all faked; what is under test is the rule that a
 * public reply states only what the seller can prove, and that the floor when it cannot is the
 * seller's own template rather than a fluent paragraph.
 */
class ReviewDraftComposerTest {

    private static final UUID ORG = UUID.fromString("7f3a1c9e-0000-4000-8000-000000000001");
    private static final UUID REVIEW = UUID.fromString("d1e2f3a4-0000-4000-8000-000000000006");
    private static final UUID PRODUCT = UUID.fromString("0811fead-0000-4000-8000-000000000007");
    private static final String BODY = "괜찮긴한데 잘떨어지네요 실리콘으로 붙였네요";
    private static final String TEMPLATE = "저희 제품을 이용해 주셔서 감사합니다. 남겨주신 후기 잘 읽었습니다.";

    private InquiryEvidenceRetriever retriever;
    private ReviewReplyDraftService drafts;
    private ReviewDraftEvidenceRepository evidence;
    private ReviewReplyTemplateService templates;
    private AgentDraftService model;
    private AgentQuotaService quota;
    private ReviewDraftComposer composer;
    private ReviewIssueEvidenceRepository issueEvidenceRepo;
    private ReviewIssueRepository issueRepo;

    @BeforeEach
    void setUp() {
        retriever = mock(InquiryEvidenceRetriever.class);
        drafts = mock(ReviewReplyDraftService.class);
        evidence = mock(ReviewDraftEvidenceRepository.class);
        templates = mock(ReviewReplyTemplateService.class);
        model = mock(AgentDraftService.class);
        quota = mock(AgentQuotaService.class);
        issueEvidenceRepo = mock(ReviewIssueEvidenceRepository.class);
        ReviewIssueEvidenceRepository issueEvidence = issueEvidenceRepo;
        issueRepo = mock(ReviewIssueRepository.class);
        ReviewIssueRepository issues = issueRepo;

        when(retriever.namedProduct(ORG, PRODUCT)).thenReturn(PRODUCT);
        when(templates.resolve(eq(ORG), any(ReviewReplyTemplateKey.class)))
                .thenReturn(new ReviewReplyTemplateService.Resolved(TEMPLATE, false));
        when(drafts.currentVersion(REVIEW)).thenReturn(0);
        when(drafts.saveAs(eq(ORG), eq(REVIEW), anyString(), anyString(), anyInt(), any()))
                .thenAnswer(call -> new ReviewReplyDraftView(1, call.getArgument(3), "f".repeat(64),
                        "review-reply-v1", Instant.parse("2026-09-03T00:00:00Z")));
        when(model.isEnabledFor(ORG)).thenReturn(true);
        when(model.versionFor(ORG)).thenReturn("test-model");
        when(quota.consume(eq(ORG), eq(AgentUsageKind.DRAFT), any())).thenReturn(new QuotaDecision(true, null, 1, 200));
        when(issueEvidence.findByOrgIdAndReviewId(ORG, REVIEW)).thenReturn(List.of());

        composer = new ReviewDraftComposer(retriever, drafts, evidence, templates, model, quota,
                mock(DraftEvidenceSnippets.class), issueEvidence, issues,
                mock(com.sellerops.knowledge.candidate.KnowledgeCandidateService.class));
    }

    private static Review review() {
        Review review = new Review();
        review.setId(REVIEW);
        review.setOrgId(ORG);
        review.setProductId(PRODUCT);
        review.setRating(4);
        review.setBody(BODY);
        return review;
    }

    private void retrieval(DraftKnowledgeState state, ScopedPassage... passages) {
        // The derived constructor maps NO_LIBRARY to productOutcome ABSENT — an empty library, which is
        // what 「이 상품에 아직 지식이 없습니다」 means and what §E treats as always worth saying once.
        when(retriever.retrieveFor(eq(ORG), eq(PRODUCT), any(), any()))
                .thenReturn(new InquiryEvidence(PRODUCT, state, List.of(passages), null, 0));
    }

    private static ScopedPassage productPassage(String text) {
        return new ScopedPassage(KnowledgeScope.PRODUCT, "부착 방법", text,
                UUID.fromString("a1b2c3d4-0000-4000-8000-000000000004"),
                UUID.fromString("e5f6a7b8-0000-4000-8000-000000000005"),
                "product-knowledge/USAGE:판매자", 0.9);
    }

    private static ScopedPassage policyPassage(String text) {
        return new ScopedPassage(KnowledgeScope.ORG_OPERATIONS, "배송 안내", text,
                UUID.fromString("a1b2c3d4-0000-4000-8000-000000000006"),
                UUID.fromString("e5f6a7b8-0000-4000-8000-000000000007"),
                "org-knowledge/SHIPPING_POLICY:판매자", 0.9);
    }

    /**
     * <b>The sentence a reopen shows is the sentence the generation showed</b> — Retrieval Runtime
     * Closure v1 §1.
     *
     * <p>The stored version has carried {@code answer_basis} since Grounded Review Drafting v1 and
     * nothing read it back, so 「근거 있음 / 기본 문구」 existed only in the browser session that
     * pressed the button. It is chosen HERE, by one rule, so the two renderings of one fact cannot
     * drift: a reopen that recomputed it would have to re-run the retrieval, and two of that
     * retrieval's three stages are model calls made afresh on every search.
     */
    @Test
    @DisplayName("the basis sentence is one rule, so a reopen says what the generation said")
    void theBasisSentenceIsReadBackNotRecomputed() {
        // Exactly what the generation reports, for a grounded draft with citations.
        retrieval(DraftKnowledgeState.GROUNDED, productPassage("실리콘 표면에는 부착되지 않습니다."));
        when(model.draftReviewReply(eq(ORG), eq(BODY), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answer("실리콘 표면에는 부착되지 않습니다. 확인 부탁드립니다.", "실리콘 표면에는 부착되지 않습니다"));
        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");
        assertThat(view.answerBasis()).isEqualTo("GROUNDED");
        assertThat(view.answerBasisNote())
                .isEqualTo(ReviewDraftComposer.basisNoteOf("GROUNDED", true))
                .isEqualTo(ReviewDraftComposer.BASIS_GROUNDED_NOTE);

        // The same rule, applied to what a read path holds: the row's basis and whether the version
        // recorded any citations.
        assertThat(ReviewDraftComposer.basisNoteOf("NO_ANSWER_BASIS", false))
                .isEqualTo(ReviewDraftComposer.BASIS_NONE_NOTE);
        // GROUNDED with no citation rows is the template floor: a model refused after the retrieval
        // succeeded, and the sentence has to say what the seller is looking at.
        assertThat(ReviewDraftComposer.basisNoteOf("GROUNDED", false))
                .isEqualTo(ReviewDraftComposer.BASIS_NONE_NOTE);
        // Not recorded is a third statement, and the screen makes none.
        assertThat(ReviewDraftComposer.basisNoteOf(null, true)).isNull();
    }

    @Test
    @DisplayName("a draft grounded in the company's policy does not then ask for a product standard")
    void groundedIsGroundedWhicheverLaneAnsweredIt() {
        // Observed live 2026-09-03: 「배송이 너무 느려서 실망했습니다」 was answered from the shipping
        // policy and the same screen asked whether a PRODUCT standard for it existed — a grounded
        // draft asking for facts it had just used, about the wrong corpus.
        retrieval(DraftKnowledgeState.GROUNDED, policyPassage("평일 오후 2시 이전 결제 건은 당일 출고됩니다."));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.knowledgeGaps())
                .as("nothing about the product is missing that this reply needed")
                .noneMatch(g -> "PRODUCT".equals(g.scope()));
    }

    @Test
    @DisplayName("no evidence: the model writes thanks and empathy from the review alone — THANKS_ONLY, no citations (B368)")
    void withoutEvidenceTheModelWritesFromTheReviewAlone() {
        retrieval(DraftKnowledgeState.NO_LIBRARY);
        ArgumentCaptor<List<com.sellerops.agent.llm.AgentDraftGenerator.Passage>> shown = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> reading = ArgumentCaptor.forClass(String.class);
        when(model.draftReviewReply(eq(ORG), eq(BODY), shown.capture(), eq(TEMPLATE), reading.capture()))
                .thenReturn(answer("괜찮게 봐 주셨는데 잘 떨어져서 불편하셨겠어요. 불편을 드려 죄송합니다."));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(shown.getValue()).as("nothing the seller registered reached the model").isEmpty();
        // The review is read, not its rating: praise and a complaint together, the complaint quoted back.
        assertThat(reading.getValue()).contains("만족한 점과 불편한 점이 함께").contains("잘떨어지네요");
        assertThat(view.authorKind()).isEqualTo("MODEL");
        assertThat(view.answerBasis()).isEqualTo(ReviewDraftComposer.BASIS_THANKS_ONLY);
        assertThat(view.answerBasisNote()).isEqualTo(ReviewDraftComposer.BASIS_THANKS_ONLY_NOTE);
        assertThat(view.evidence()).isEmpty();
        verify(evidence, never()).save(any(ReviewDraftEvidence.class));
        assertThat(view.unavailableMessage()).isNull();
        // <b>No ask</b> (Pilot QA, 2026-09-06): nothing about the REVIEW says an answer was owed.
        assertThat(view.knowledgeGaps()).isEmpty();
    }

    @Test
    @DisplayName("no evidence: a product figure, an order state or a promise is refused BEFORE save — nothing is saved (B368)")
    void withoutEvidenceAnInventedFactIsRefusedAndNothingIsSaved() {
        retrieval(DraftKnowledgeState.NO_LIBRARY);
        for (String invented : List.of("이 제품은 350g으로 가벼운 편입니다.",
                "주문하신 상품은 이미 배송 완료로 처리되었습니다.",
                "다음 주문은 꼭 빠르게 보내 드리겠습니다.")) {
            when(model.draftReviewReply(eq(ORG), eq(BODY), any(), eq(TEMPLATE), nullable(String.class)))
                    .thenReturn(answer("후기 감사합니다. " + invented));
            GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");
            assertThat(view.draft()).as(invented).isNull();
            assertThat(view.authorKind()).isNull();
            assertThat(view.unavailableMessage()).contains("AI 초안을 저장하지 않았습니다").contains("초안은 바뀌지 않았습니다");
        }
        verify(drafts, never()).saveAs(any(), any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("capability off / model silent: nothing is saved and the template never goes in silently (B368)")
    void aFailedPressSavesNothing() {
        retrieval(DraftKnowledgeState.NO_LIBRARY);
        GeneratedReviewDraftView silent = composer.compose(ORG, review(), BODY, "SELLER:u1");
        assertThat(silent.draft()).isNull();
        assertThat(silent.unavailableMessage()).isEqualTo(ReviewDraftComposer.MODEL_FAILED);

        when(model.isEnabledFor(ORG)).thenReturn(false);
        GeneratedReviewDraftView off = composer.compose(ORG, review(), BODY, "SELLER:u1");
        assertThat(off.draft()).isNull();
        assertThat(off.unavailableMessage()).isEqualTo(ReviewDraftComposer.CAPABILITY_OFF);
        verify(drafts, never()).saveAs(any(), any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("no evidence + the issue extractor recorded this review: the ask is filed, naming the customer's words")
    void withoutEvidenceButRecordedAsAnIssueTheAskIsFiled() {
        // The mechanism this product actually has for «a complaint the rating cannot see»: the issue
        // extractor. When it caught the review, the ask is exactly the one it always was.
        retrieval(DraftKnowledgeState.NO_LIBRARY);
        java.util.UUID issueId = java.util.UUID.randomUUID();
        ReviewIssueEvidence row = new ReviewIssueEvidence();
        row.setIssueId(issueId);
        ReviewIssue issue = new ReviewIssue();
        issue.setTitle("접착 탈락");
        when(issueEvidenceRepo.findByOrgIdAndReviewId(ORG, REVIEW)).thenReturn(List.of(row));
        when(issueRepo.findById(issueId)).thenReturn(Optional.of(issue));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.knowledgeGaps()).hasSize(1);
        assertThat(view.knowledgeGaps().get(0).scope()).isEqualTo("PRODUCT");
        // The extractor named what keeps happening, so the ask is about THAT rather than about one
        // customer's sentence — `subjectFor` has always preferred the issue title when there is one.
        assertThat(view.knowledgeGaps().get(0).subjectKind()).isEqualTo("ISSUE");
        assertThat(view.knowledgeGaps().get(0).question()).contains("접착 탈락");
        assertThat(view.knowledgeGaps().get(0).productId()).isEqualTo(PRODUCT.toString());
    }

    @Test
    @DisplayName("with evidence: the model writes inside it, the version is stamped MODEL, and the citations are stored")
    void withEvidenceTheModelWritesInsideIt() {
        retrieval(DraftKnowledgeState.GROUNDED,
                productPassage("표면의 먼지와 기름기를 닦아낸 뒤 눌러 붙여 주세요."));
        when(model.draftReviewReply(eq(ORG), eq(BODY), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answer("후기 감사합니다. 부착 전 표면의 먼지를 닦아 주시면 더 잘 붙습니다.", "표면의 먼지와 기름기를 닦아낸 뒤"));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.authorKind()).isEqualTo("MODEL");
        assertThat(view.answerBasis()).isEqualTo("GROUNDED");
        assertThat(view.draft().body()).contains("표면의 먼지");
        assertThat(view.evidence()).hasSize(1);
        assertThat(view.evidence().get(0).kind()).isEqualTo("PRODUCT_KNOWLEDGE");
        assertThat(view.evidence().get(0).scopeLabel()).isEqualTo("상품 정보");
        assertThat(view.evidence().get(0).snippet()).contains("먼지와 기름기");
        verify(evidence).save(any(ReviewDraftEvidence.class));
        // The product lane answered, so there is nothing to ask for.
        assertThat(view.knowledgeGaps()).isEmpty();
    }

    @Test
    @DisplayName("an unsupported promise is REFUSED, not edited — and nothing is saved (B368: no silent template)")
    void anUnsupportedPromiseSavesNothing() {
        retrieval(DraftKnowledgeState.GROUNDED,
                productPassage("표면의 먼지와 기름기를 닦아낸 뒤 눌러 붙여 주세요."));
        when(model.draftReviewReply(eq(ORG), eq(BODY), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answer("불편을 드려 죄송합니다. 교환 도와드리겠습니다."));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.draft()).isNull();
        assertThat(view.authorKind()).isNull();
        assertThat(view.answerBasis()).isNull();
        assertThat(view.unavailableMessage()).contains("교환·환불·보상").contains("판매자 약속")
                .contains("AI 초안을 저장하지 않았습니다");
        assertThat(view.evidence()).isEmpty();
        verify(evidence, never()).save(any(ReviewDraftEvidence.class));
        verify(drafts, never()).saveAs(any(), any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("a spent budget is an operational fact, never a statement about the seller's knowledge")
    void anExhaustedBudgetFallsBackWithoutBlamingTheLibrary() {
        retrieval(DraftKnowledgeState.GROUNDED, productPassage("표면을 닦아낸 뒤 붙여 주세요."));
        when(quota.consume(eq(ORG), eq(AgentUsageKind.DRAFT), any()))
                .thenReturn(new QuotaDecision(false, QuotaDecision.Reason.DAILY_LLM_CALLS, 200, 200));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.draft()).isNull();
        assertThat(view.unavailableMessage()).isNotNull();
        assertThat(view.unavailableMessage()).doesNotContain("답변 기준");
        verify(drafts, never()).saveAs(any(), any(), anyString(), anyString(), anyInt(), any());
        verify(model, never()).draftReviewReply(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("the org's own wording is reported as the org's — and is never saved in place of a failed press (B368)")
    void theOrgTemplateIsReportedAsSuch() {
        retrieval(DraftKnowledgeState.NO_MATCH);
        when(templates.resolve(eq(ORG), any(ReviewReplyTemplateKey.class)))
                .thenReturn(new ReviewReplyTemplateService.Resolved("선바로입니다. 후기 감사합니다.", true));

        GeneratedReviewDraftView view = composer.compose(ORG, review(), BODY, "SELLER:u1");

        assertThat(view.draft()).isNull();
        assertThat(view.templateSource()).isEqualTo("ORG");
        assertThat(view.templateCategory()).isEqualTo("positive_reply");
    }

    // ------------------------------------------------------------------------------------------------ B369 //

    private static Review reviewOf(String body, int rating) {
        Review review = review();
        review.setBody(body);
        review.setRating(rating);
        return review;
    }

    private static ScopedPassage passage(KnowledgeScope scope, String heading, String text, int n) {
        return new ScopedPassage(scope, heading, text,
                UUID.fromString("a1b2c3d4-0000-4000-8000-00000000010" + n),
                UUID.fromString("e5f6a7b8-0000-4000-8000-00000000010" + n),
                "product-knowledge/SPEC:판매자", 0.9);
    }

    private static Optional<com.sellerops.agent.llm.AgentDraftService.ReviewAnswer> answerCiting(String text,
            String... idEqualsQuote) {
        List<com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse> used = new java.util.ArrayList<>();
        for (String u : idEqualsQuote) {
            String[] iq = u.split("=", 2);
            used.add(new com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse(iq[0], iq[1]));
        }
        return Optional.of(new com.sellerops.agent.llm.AgentDraftService.ReviewAnswer(text, used));
    }

    private ReviewReplyDraftService.Provenance savedProvenance() {
        ArgumentCaptor<ReviewReplyDraftService.Provenance> p = ArgumentCaptor.forClass(ReviewReplyDraftService.Provenance.class);
        verify(drafts).saveAs(eq(ORG), eq(REVIEW), anyString(), anyString(), anyInt(), p.capture());
        return p.getValue();
    }

    @Test
    @DisplayName("B369 counterexample: one shared review word (보냉) is not a citation — saved 「리뷰만 참고」, no citations")
    void aCitationTheReplyOnlySharesTheReviewsWordWithGroundsNothing() {
        String body = "보냉이 좋아요";
        retrieval(DraftKnowledgeState.GROUNDED, passage(KnowledgeScope.PRODUCT, "보냉 시간", "합성 보냉병은 6시간 보냉됩니다.", 1));
        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting("보냉에 만족하셨다니 기쁩니다.", "근거 1=6시간 보냉됩니다"));

        GeneratedReviewDraftView view = composer.compose(ORG, reviewOf(body, 5), body, "SELLER:u1");

        assertThat(view.authorKind()).isEqualTo("MODEL");
        assertThat(view.answerBasis()).isEqualTo("THANKS_ONLY");
        assertThat(view.answerBasisNote()).contains("리뷰 내용만");
        assertThat(view.evidence()).isEmpty();
        verify(evidence, never()).save(any(ReviewDraftEvidence.class));
        assertThat(savedProvenance().basis()).isEqualTo("THANKS_ONLY");
    }

    @Test
    @DisplayName("B369: the same citation is kept when the reply states what it says (6시간) — and only that passage")
    void aCitationTheReplyDrawsOnIsKeptAndTheUnusedCandidateIsNot() {
        String body = "보냉이 좋아요";
        retrieval(DraftKnowledgeState.GROUNDED,
                passage(KnowledgeScope.PRODUCT, "보냉 시간", "합성 보냉병은 6시간 보냉됩니다.", 1),
                passage(KnowledgeScope.PRODUCT, "세척 방법", "뚜껑 패킹은 분리해 미온수로 세척해 주세요.", 2));
        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting("보냉에 만족하셨다니 기쁩니다. 6시간 보냉되는 제품이라 오래 시원하게 드실 수 있어요.",
                        "근거 1=6시간 보냉됩니다"));

        GeneratedReviewDraftView view = composer.compose(ORG, reviewOf(body, 5), body, "SELLER:u1");

        assertThat(view.answerBasis()).isEqualTo("GROUNDED");
        assertThat(view.evidence()).hasSize(1);
        assertThat(view.evidence().get(0).snippet()).contains("6시간");
        verify(evidence, org.mockito.Mockito.times(1)).save(any(ReviewDraftEvidence.class));
    }

    @Test
    @DisplayName("B369: a figure is held when its citation is not the passage's words, or cites a past answer")
    void anUnverifiedOrPastAnswerCitationDoesNotPassAClaim() {
        String body = "보냉이 좋아요";
        String reply = "보냉에 만족하셨다니 기쁩니다. 6시간 보냉되는 제품입니다.";
        for (ScopedPassage shown : List.of(
                passage(KnowledgeScope.PRODUCT, "보냉 시간", "합성 보냉병은 6시간 보냉됩니다.", 1),
                passage(KnowledgeScope.PAST_ANSWER, "지난 답변", "합성 보냉병은 6시간 보냉됩니다.", 2))) {
            org.mockito.Mockito.clearInvocations(drafts, evidence);
            retrieval(DraftKnowledgeState.GROUNDED, shown);
            String quote = shown.scope() == KnowledgeScope.PAST_ANSWER ? "근거 1=6시간 보냉됩니다" : "근거 1=12시간 보냉 유지됩니다";
            when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                    .thenReturn(answerCiting(reply, quote));
            GeneratedReviewDraftView view = composer.compose(ORG, reviewOf(body, 5), body, "SELLER:u1");
            assertThat(view.draft()).as(shown.scope().name()).isNull();
            assertThat(view.unavailableMessage()).contains("근거에 없는 수치");
            verify(drafts, never()).saveAs(any(), any(), anyString(), anyString(), anyInt(), any());
            verify(evidence, never()).save(any(ReviewDraftEvidence.class));
        }
    }

    @Test
    @DisplayName("B369 H18: a general delivery period passes only with the citation that states it; an order's state never")
    void theGeneralDeliveryPeriodPassesOnlyWithItsCitation() {
        String body = "배송이 일주일이나 걸렸어요.";
        retrieval(DraftKnowledgeState.GROUNDED, passage(KnowledgeScope.ORG_OPERATIONS, "배송 기간", "택배 배송은 보통 1~2일 걸립니다.", 1));
        String reply = "보통 1~2일이면 받으실 수 있는데 일주일이나 걸려 불편하셨겠어요. 죄송합니다.";

        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting(reply));
        assertThat(composer.compose(ORG, reviewOf(body, 1), body, "SELLER:u1").draft()).as("uncited").isNull();

        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting(reply, "근거 1=택배 배송은 보통 1~2일 걸립니다"));
        GeneratedReviewDraftView cited = composer.compose(ORG, reviewOf(body, 1), body, "SELLER:u1");
        assertThat(cited.draft().body()).isEqualTo(reply);
        assertThat(cited.answerBasis()).isEqualTo("GROUNDED");
        assertThat(cited.reviewStatus()).as("the delay is answered").isNull();

        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting("주문하신 상품은 1~2일 내 도착합니다. 불편을 드려 죄송합니다.",
                        "근거 1=택배 배송은 보통 1~2일 걸립니다"));
        assertThat(composer.compose(ORG, reviewOf(body, 1), body, "SELLER:u1").draft()).as("this order's arrival").isNull();
    }

    @Test
    @DisplayName("B369 ②: a safe draft that skips the complaint is saved and marked 「검토 필요」 with the complaint as the reason")
    void aSafeDraftThatSkipsTheComplaintIsSavedAndMarked() {
        String body = "배송은 빨랐는데 뚜껑이 잘 안 닫혀서 물이 새요.";
        retrieval(DraftKnowledgeState.NO_LIBRARY);
        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting("빨리 받으셨다니 기쁩니다. 소중한 후기 감사합니다."));

        GeneratedReviewDraftView view = composer.compose(ORG, reviewOf(body, 5), body, "SELLER:u1");

        assertThat(view.authorKind()).isEqualTo("MODEL");
        assertThat(view.draft()).isNotNull();
        assertThat(view.reviewStatus()).isEqualTo("NEEDS_REVIEW");
        assertThat(view.reviewReason()).contains("「뚜껑이 잘 안 닫혀서 물이 새요」");

        when(model.draftReviewReply(eq(ORG), eq(body), any(), eq(TEMPLATE), nullable(String.class)))
                .thenReturn(answerCiting("빨리 받으셨는데 뚜껑이 잘 안 닫혀 물이 새서 불편하셨겠어요. 죄송합니다."));
        GeneratedReviewDraftView answered = composer.compose(ORG, reviewOf(body, 5), body, "SELLER:u1");
        assertThat(answered.reviewStatus()).isNull();
        assertThat(answered.reviewReason()).isNull();
    }

    /** The fake writer's answer (B369): a reply, and 「근거 1」 cited with each quote — the first shown passage. */
    private static Optional<com.sellerops.agent.llm.AgentDraftService.ReviewAnswer> answer(String text, String... quotes) {
        List<com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse> used = new java.util.ArrayList<>();
        for (String q : quotes) {
            used.add(new com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse("근거 1", q));
        }
        return Optional.of(new com.sellerops.agent.llm.AgentDraftService.ReviewAnswer(text, used));
    }
}
