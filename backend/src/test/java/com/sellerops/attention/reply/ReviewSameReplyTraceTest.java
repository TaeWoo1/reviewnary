package com.sellerops.attention.reply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sellerops.agent.llm.AgentDraftService;
import com.sellerops.channel.Channel;
import com.sellerops.channel.ChannelRepository;
import com.sellerops.channel.ChannelStatus;
import com.sellerops.review.Review;
import com.sellerops.review.ReviewRepository;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * B366 — why ten different NAVER reviews end up with the same reply, traced through the real paths.
 *
 * <p>Ten synthetic rows go in through the seller's own 엑셀 가져오기 endpoint, a product knowledge source is registered,
 * each review is marked 대응 필요, and then every place a reply body can come from is read: the rule suggestion the
 * prep view offers, what an untouched 저장 of that suggestion is stamped as, and what 「AI 답변 초안」 saves and says —
 * right after generation and again on reopen. The model is a FAKE that returns a sentence keyed to the review it was
 * handed; nothing here measures reply quality, only which path wrote the text and what the screen is told about it.
 *
 * <p>{@link #trace()} writes the per-row table to {@code build/review-same-reply-trace.txt}; the other tests pin the
 * fixed contract.
 */
@SpringBootTest(properties = {
        "sellerops.seed.enabled=false",
        "sellerops.vault.master-key-base64=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "sellerops.mail.mode=off"
})
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(
        classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class ReviewSameReplyTraceTest {

    @org.springframework.test.context.DynamicPropertySource
    static void isolatedDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () ->
                "jdbc:h2:mem:sellerops_review_same_reply;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ChannelRepository channels;
    @Autowired ReviewRepository reviews;
    @MockBean AgentDraftService model;
    @Autowired ReviewReplyDraftService draftRows;
    @Autowired ReviewReplyApprovalService approvalRows;

    /** id, rating, body, 답글여부. Same star, different subjects; praise + complaint; short ones; one already answered. */
    static final String[][] ROWS = {
            {"SYN-RV-01", "5", "배송이 하루 만에 왔어요. 포장도 꼼꼼했어요.", "N"},
            {"SYN-RV-02", "5", "보냉이 오래가서 여름 출근길에 딱이에요.", "N"},
            {"SYN-RV-03", "5", "색상이 사진이랑 똑같고 예뻐요.", "N"},
            {"SYN-RV-04", "5", "좋아요", "N"},
            {"SYN-RV-05", "5", "배송은 빨랐는데 뚜껑이 잘 안 닫혀서 물이 새요.", "N"},
            {"SYN-RV-06", "4", "세척이 조금 불편하지만 보냉은 만족해요.", "N"},
            {"SYN-RV-07", "3", "생각보다 무거워요.", "N"},
            {"SYN-RV-08", "2", "뚜껑에서 물이 새요.", "N"},
            {"SYN-RV-09", "1", "배송이 일주일이나 걸렸어요.", "N"},
            {"SYN-RV-10", "5", "굿", "Y"},
    };
    /** The fake model "fails" on these (returns nothing) — the template floor after a GROUNDED retrieval. */
    static final List<String> MODEL_SILENT = List.of("SYN-RV-05", "SYN-RV-08");

    /** Which reviews the fake model stays silent on in this test (the trace keeps {@link #MODEL_SILENT}). */
    private List<String> silent = MODEL_SILENT;
    private String token;
    private UUID org;
    private UUID productId;
    private String accountPath;
    private final Map<String, String> refById = new LinkedHashMap<>();
    private final List<String> modelSaw = new ArrayList<>();
    /** The 「후기 읽기」 line the fake model was handed, per review (B368). */
    private final Map<String, String> readingSaw = new LinkedHashMap<>();
    /** Hand-written replies the fake model returns for these reviews instead of its marker sentence (B368). */
    private Map<String, String> scripted = Map.of();
    /**
     * B369: the sentences the fake model says it took from the passages, per review — cited by the 「근거 n」 of the passage
     * that holds each, as a model reads them. A review with none cites EVERY passage it was shown, by its first sentence:
     * what B368 recorded for every press, so the verification has to refuse the citations the reply never drew on.
     */
    private Map<String, List<String>> cites = Map.of();
    /** B370: replies keyed by words of a review body a test rewrote (checked before {@link #ROWS}). */
    private Map<String, String> byBody = Map.of();
    /** B369: what the fake model was shown, per review (diagnostics for the citation tests). */
    private final Map<String, List<String>> shownSaw = new LinkedHashMap<>();

    private List<com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse> citesFor(String id,
            List<com.sellerops.agent.llm.AgentDraftGenerator.Passage> shown) {
        List<com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse> used = new ArrayList<>();
        for (int i = 0; i < shown.size(); i++) {
            String text = shown.get(i).text();
            List<String> quotes = cites.containsKey(id) ? cites.get(id)
                    : List.of(text.split("(?<=[.!?])\\s+")[0]);
            for (String q : quotes) {
                if (text.contains(q)) {
                    used.add(new com.sellerops.agent.llm.AgentDraftResponseParser.ReviewUse("근거 " + (i + 1), q));
                }
            }
        }
        return used;
    }

    /** B369: replies that DO draw on a passage, and the sentence each took. */
    static final String LEAK_FROM_EVIDENCE =
            "뚜껑에서 물이 새서 많이 불편하셨겠어요. 뚜껑은 끝까지 돌려 잠그면 물이 새지 않습니다. 불편을 드려 죄송합니다.";
    static final String COLOR_FROM_EVIDENCE = "색상이 사진과 똑같아 마음에 드셨다니 다행이에요. 자연광에서 촬영해 실물 색상을 그대로 담았습니다.";
    static final Map<String, List<String>> CITES = Map.of(
            "SYN-RV-02", List.of("6시간 보냉됩니다", "보냉이 6시간 오래갑니다"),
            "SYN-RV-03", List.of("실물 색상과 사진이 똑같도록 자연광에서 촬영했습니다"),
            "SYN-RV-08", List.of("뚜껑은 끝까지 돌려 잠그면 물이 새지 않습니다"));

    /** B368: hand-written acknowledgement replies — the kind the prompt asks for. Fake model: path only, no quality claim. */
    static final Map<String, String> ACKNOWLEDGE = Map.of(
            "SYN-RV-01", "하루 만에 받으시고 포장도 꼼꼼하다고 느끼셨다니 기쁩니다. 소중한 후기 감사합니다.",
            "SYN-RV-02", "보냉이 오래가 여름 출근길에 딱 맞으셨다니 기쁩니다. 6시간 보냉되는 제품이라 출근길에도 시원하게 드실 수 있어요.",
            "SYN-RV-03", "색상이 사진과 똑같아 마음에 드셨다니 다행이에요. 예쁘게 써 주세요.",
            "SYN-RV-04", "좋게 봐 주셔서 감사합니다.",
            "SYN-RV-05", "빨리 받으셨는데 뚜껑이 잘 안 닫혀 물이 새서 불편하셨겠어요. 불편을 드려 죄송합니다.",
            "SYN-RV-06", "보냉에 만족하셨다니 기쁘고, 세척이 불편하셨던 점은 죄송합니다.",
            "SYN-RV-07", "생각보다 무겁게 느끼셨군요. 솔직한 후기 감사합니다.",
            "SYN-RV-08", "뚜껑에서 물이 새서 많이 불편하셨겠어요. 정말 죄송합니다.",
            "SYN-RV-09", "일주일이나 기다리시느라 답답하셨겠어요. 불편을 드려 죄송합니다.");

    @BeforeEach
    void seller() throws Exception {
        Channel c = channels.findByCode("NAVER").orElseGet(() -> {
            Channel row = new Channel();
            row.setCode("NAVER");
            row.setNameKo("네이버 스마트스토어");
            row.setStatus(ChannelStatus.AVAILABLE);
            row.setSupportsReview(true);
            row.setSupportsProduct(true);
            return channels.save(row);
        });
        token = null;
        JsonNode created = send(post("/api/auth/signup"), Map.of("email", UUID.randomUUID() + "@qa.example",
                "password", "Fixture-Only-123ABC!", "name", "합성 판매자", "orgName", "합성 스토어", "termsAccepted", true));
        token = send(post("/api/auth/login"), Map.of("email", created.at("/user/email").asText(),
                "password", "Fixture-Only-123ABC!")).path("token").asText();
        org = UUID.fromString(created.at("/user/orgId").asText());
        String account = send(post("/api/seller-accounts/api-channel"),
                Map.of("channelId", c.getId().toString(), "alias", "합성 네이버")).path("id").asText();
        accountPath = "/api/seller-accounts/" + account;

        // 엑셀 가져오기 — the seller's own upload path, NAVER export headers.
        MockMultipartFile file = new MockMultipartFile("file", "naver_reviews_synthetic.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx());
        JsonNode uploaded = send(multipart("/api/uploads").file(file)
                .param("channelId", c.getId().toString()).param("uploadType", "REVIEW"), null);
        assertThat(uploaded.path("successRows").asInt()).isEqualTo(ROWS.length);

        productId = null;
        for (Review r : reviews.findAllByOrgId(org)) {
            refById.put(r.getExternalId(), "review:" + r.getId());
            productId = r.getProductId();
        }
        assertThat(refById).hasSize(ROWS.length);
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "보냉과 뚜껑", "body", "합성 보냉병은 6시간 보냉됩니다. 뚜껑은 끝까지 돌려 잠그면 물이 새지 않습니다."));
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "POLICY",
                "title", "배송 안내", "body", "평일 오후 2시 이전 주문은 당일 출고하며 배송은 보통 1~2일 걸립니다."));
        for (String[] row : ROWS) {
            if ("N".equals(row[3])) {
                send(post(accountPath + "/attention/items/" + refById.get(row[0]) + "/triage"),
                        Map.of("commandId", UUID.randomUUID().toString(), "disposition", "RESPONSE_NEEDED"));
            }
        }

        // FAKE model: a sentence keyed to the review it was handed (proves each review's own words arrived), or nothing.
        when(model.isEnabledFor(any())).thenReturn(true);
        when(model.versionFor(any())).thenReturn("fake-model-v0");
        when(model.draftReviewReply(any(), anyString(), anyList(), nullable(String.class), nullable(String.class)))
                .thenAnswer(inv -> {
            String body = inv.getArgument(1);
            for (Map.Entry<String, String> e : byBody.entrySet()) {
                if (body.contains(e.getKey())) {
                    readingSaw.put("body:" + e.getKey(), inv.getArgument(4));
                    return Optional.of(new AgentDraftService.ReviewAnswer(e.getValue(), List.of()));
                }
            }
            for (String[] row : ROWS) {
                if (body.contains(row[2])) {
                    modelSaw.add(row[0]);
                    readingSaw.put(row[0], inv.getArgument(4));
                    if (silent.contains(row[0])) {
                        return Optional.empty();
                    }
                    List<com.sellerops.agent.llm.AgentDraftGenerator.Passage> shown = inv.getArgument(2);
                    shownSaw.put(row[0], shown.stream().map(x -> x.heading() + "::" + x.text()).toList());
                    return Optional.of(new AgentDraftService.ReviewAnswer(scripted.getOrDefault(row[0],
                            "소중한 후기 감사합니다. 가짜모델-" + row[0] + " 확인했습니다."), citesFor(row[0], shown)));
                }
            }
            return Optional.empty();
        });
    }

    @Test
    void trace() throws Exception {
        List<String> lines = new ArrayList<>();
        lines.add("id|rating|reply|suggestionHash|untouchedSave->author|gen.author|gen.basis|gen.chip|gen.evidence"
                + "|gen.unavailable|reopen.author|reopen.basis|reopen.note|modelCalled");
        for (String[] row : ROWS) {
            String path = accountPath + "/attention/items/" + refById.get(row[0]) + "/reply";
            JsonNode prep = send(get(path), null);
            String suggestion = prep.at("/suggestion/body").asText();
            String untouched = "-";
            String genAuthor = "-", genBasis = "-", genEvidence = "-", genUnavailable = "-";
            String reAuthor = "-", reBasis = "-", reNote = "-";
            if ("N".equals(row[3])) {
                if (row[0].compareTo("SYN-RV-05") < 0) {
                    // What the old editor did: seed the suggestion; one 저장 without typing.
                    send(put(path + "/draft"), Map.of("body", suggestion, "baseVersion", 0));
                    untouched = send(get(path), null).path("draftAuthorKind").asText();
                }
                JsonNode gen = send(post(path + "/draft/generate"), null);
                genAuthor = gen.path("authorKind").asText();
                genBasis = gen.path("answerBasis").asText();
                genEvidence = Integer.toString(gen.path("evidence").size());
                genUnavailable = gen.path("unavailableMessage").isMissingNode() || gen.path("unavailableMessage").isNull()
                        ? "-" : gen.path("unavailableMessage").asText();
                JsonNode reopened = send(get(path), null);
                reAuthor = reopened.path("draftAuthorKind").asText();
                reBasis = reopened.path("draftAnswerBasis").asText();
                reNote = reopened.path("draftAnswerBasisNote").asText();
            }
            lines.add(String.join("|", row[0], row[1], row[3], Integer.toHexString(suggestion.hashCode()), untouched,
                    genAuthor, genBasis, "GROUNDED".equals(genBasis) ? "근거 있음" : "기본 문구", genEvidence,
                    genUnavailable, reAuthor, reBasis, reNote, Boolean.toString(modelSaw.contains(row[0]))));
        }
        Files.write(Path.of("build/review-same-reply-trace-b368.txt"), lines, StandardCharsets.UTF_8);
        lines.forEach(System.out::println);
    }

    private String path(String id) {
        return accountPath + "/attention/items/" + refById.get(id) + "/reply";
    }

    @Test
    void aTemplateSavedUntouchedIsTheTemplatesOnReopenAndTheFirstEditIsTheSellers() throws Exception {
        String path = path("SYN-RV-01");
        String suggestion = send(get(path), null).at("/suggestion/body").asText();
        // Opening alone saved nothing.
        assertThat(send(get(path), null).path("draft").isNull()).isTrue();

        send(put(path + "/draft"), Map.of("body", "  " + suggestion + "\n", "baseVersion", 0));
        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftAuthorKind").asText()).isEqualTo("RULE");

        // B368: the AI press on a review with no matching evidence now asks the model for thanks and empathy from the
        // review alone — a new MODEL version, THANKS_ONLY, no citations — and the press's answer and the reopen agree.
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(modelSaw).contains("SYN-RV-01");
        assertThat(gen.at("/draft/version").asInt()).isEqualTo(2);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(gen.path("answerBasis").asText()).isEqualTo("THANKS_ONLY");
        assertThat(gen.path("evidence").size()).isZero();
        JsonNode afterPress = send(get(path), null);
        assertThat(afterPress.path("draftAuthorKind").asText()).isEqualTo("MODEL");
        assertThat(afterPress.path("draftAnswerBasis").asText()).isEqualTo("THANKS_ONLY");
        assertThat(afterPress.path("draftAnswerBasisNote").asText()).isEqualTo(gen.path("answerBasisNote").asText());
        assertThat(afterPress.path("draftEvidence").size()).isZero();

        send(put(path + "/draft"), Map.of("body", suggestion + " 하루 만에 받으셨다니 다행입니다.", "baseVersion",
                gen.at("/draft/version").asInt()));
        assertThat(send(get(path), null).path("draftAuthorKind").asText()).isEqualTo("SELLER");
    }

    @Test
    void evidenceFoundButTheModelWroteNothingSavesNothing() throws Exception {
        // B368: before, the template went in as RULE/EVIDENCE_UNUSED. Now nothing is saved and the screen says so.
        String path = path("SYN-RV-05");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(modelSaw).contains("SYN-RV-05");
        assertThat(gen.path("draft").isNull()).isTrue();
        assertThat(gen.path("authorKind").isNull()).isTrue();
        assertThat(gen.path("answerBasis").isNull()).isTrue();
        assertThat(gen.path("evidence").size()).isZero();
        assertThat(gen.path("unavailableMessage").asText()).contains("AI 초안을 만들지 못했습니다")
                .contains("초안은 바뀌지 않았습니다");

        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draft").isNull()).isTrue();
        assertThat(reopened.path("draftAuthorKind").isNull()).isTrue();
    }

    @Test
    void aModelDraftIsStampedAndCitedAsTheModelsOnReopen() throws Exception {
        silent = List.of();
        scripted = Map.of("SYN-RV-08", LEAK_FROM_EVIDENCE);
        cites = CITES;
        String path = path("SYN-RV-08");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(gen.path("answerBasis").asText()).isEqualTo("GROUNDED");
        assertThat(gen.at("/draft/body").asText()).isEqualTo(LEAK_FROM_EVIDENCE);
        // B369: only the passage the reply drew on — not the shipping policy that was also a candidate.
        assertThat(gen.path("evidence").findValuesAsText("title")).containsExactly("보냉과 뚜껑");

        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftAuthorKind").asText()).isEqualTo("MODEL");
        assertThat(reopened.path("draftAnswerBasis").asText()).isEqualTo("GROUNDED");
        assertThat(reopened.path("draftEvidence").size()).isEqualTo(gen.path("evidence").size());
    }

    @Test
    void anIdenticalRegenerationAnswersWithTheStoredVersionAndAddsNoCitations() throws Exception {
        silent = List.of();
        scripted = Map.of("SYN-RV-08", LEAK_FROM_EVIDENCE);
        cites = CITES;
        String path = path("SYN-RV-08");
        JsonNode first = send(post(path + "/draft/generate"), null);
        int cited = send(get(path), null).path("draftEvidence").size();
        assertThat(cited).isPositive();

        JsonNode again = send(post(path + "/draft/generate"), null);
        assertThat(again.at("/draft/version").asInt()).isEqualTo(first.at("/draft/version").asInt());
        assertThat(again.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(again.path("answerBasis").asText()).isEqualTo("GROUNDED");
        assertThat(again.path("evidence").size()).isEqualTo(cited);
        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftEvidence").size()).as("no second set of citations on the same version")
                .isEqualTo(cited);
        assertThat(reopened.path("draftEvidence").toString()).isEqualTo(first.path("evidence").toString());
    }

    @Test
    void aStoredTemplateVersionIsReportedAsStoredWhenAGroundedPressWritesTheSameText() throws Exception {
        // Untouched template first (RULE, no basis); then an AI press whose evidence IS found but whose model is silent.
        // B368: the press saves nothing, so the stored version is still the head, exactly as it was.
        String path = path("SYN-RV-05");
        String suggestion = send(get(path), null).at("/suggestion/body").asText();
        send(put(path + "/draft"), Map.of("body", suggestion, "baseVersion", 0));
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(modelSaw).contains("SYN-RV-05");
        assertThat(gen.path("draft").isNull()).isTrue();
        JsonNode reopened = send(get(path), null);
        assertThat(reopened.at("/draft/version").asInt()).isEqualTo(1);
        assertThat(reopened.at("/draft/body").asText()).isEqualTo(suggestion);
        assertThat(reopened.path("draftAuthorKind").asText()).isEqualTo("RULE");
        assertThat(reopened.path("draftAnswerBasis").isNull()).isTrue();
    }

    @Test
    void aSellerStampAlreadyStoredIsNeverRewrittenByALaterPress() throws Exception {
        // A version saved as the seller's before this change, with the template's exact words.
        String path = path("SYN-RV-02");
        String suggestion = send(get(path), null).at("/suggestion/body").asText();
        UUID reviewId = UUID.fromString(refById.get("SYN-RV-02").substring("review:".length()));
        // B368: the press now always reaches the model, so the stamp under test is a legacy SELLER row holding exactly
        // the sentence the model will write — the identical-body path (B366) must answer with the stored stamp.
        draftRows.save(org, reviewId, "user:legacy", "소중한 후기 감사합니다. 가짜모델-SYN-RV-02 확인했습니다.", 0);
        assertThat(send(get(path), null).path("draftAuthorKind").asText()).isEqualTo("SELLER");

        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("SELLER");
        assertThat(send(get(path), null).path("draftAuthorKind").asText()).isEqualTo("SELLER");
        assertThat(draftRows.latest(reviewId).orElseThrow().getAuthorKind()).isEqualTo("SELLER");
    }

    @Test
    void aLegacyTemplateRowStoredAsGroundedReadsAsEvidenceUnusedAndIsNotRewritten() throws Exception {
        // Written the pre-B366 way: the template floor after a GROUNDED retrieval, stored GROUNDED with no citations.
        String path = path("SYN-RV-09");
        UUID reviewId = UUID.fromString(refById.get("SYN-RV-09").substring("review:".length()));
        draftRows.saveAs(org, reviewId, "system:legacy", "후기 남겨 주셔서 감사합니다.", 0,
                new ReviewReplyDraftService.Provenance("RULE", "templates-v1", "GROUNDED", "GROUNDED", null));
        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftAuthorKind").asText()).isEqualTo("RULE");
        assertThat(reopened.path("draftAnswerBasis").asText()).isEqualTo("EVIDENCE_UNUSED");
        assertThat(reopened.path("draftAnswerBasisNote").asText()).contains("근거는 찾았지만");
        assertThat(reopened.path("draftEvidence").size()).isZero();
        assertThat(draftRows.latest(reviewId).orElseThrow().getAnswerBasis()).as("read-time only").isEqualTo("GROUNDED");
    }

    /**
     * The final 10-row table: the baseline setup plus one evidence source each for ★5 보냉 (RV-02) and ★5 색상 (RV-03);
     * the fake model still silent on RV-05/RV-08. One AI press per open review, then a reopen. Fake model: path only.
     */
    @Test
    void traceFinal() throws Exception {
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "보냉 시간", "body", "합성 보냉병은 보냉이 6시간 오래갑니다. 여름 출근길에도 시원하게 드실 수 있습니다."));
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "색상 안내", "body", "합성 보냉병 색상은 실물 색상과 사진이 똑같도록 자연광에서 촬영했습니다."));
        List<String> lines = new ArrayList<>();
        lines.add("id|rating|reply|class|gen.author|gen.basis|chip|evidenceTitles|bodyHash|reopen.author|reopen.basis|reopen.evidence"
                + "|gen.review|reopen.review|reopen.canApprove");
        Map<String, Integer> dist = new java.util.TreeMap<>();
        for (String[] row : ROWS) {
            String path = path(row[0]);
            if ("Y".equals(row[3])) {
                JsonNode prep = send(get(path), null);
                lines.add(String.join("|", row[0], row[1], row[3], "ALREADY_ANSWERED", "-", "-", "-", "-", "-",
                        prep.path("draftAuthorKind").asText("null"), "-",
                        Integer.toString(prep.path("draftEvidence").size())));
                dist.merge("ALREADY_ANSWERED", 1, Integer::sum);
                continue;
            }
            JsonNode g = send(post(path + "/draft/generate"), null);
            JsonNode re = send(get(path), null);
            String basis = g.path("answerBasis").asText("null");
            String cls = g.path("draft").isNull() ? "NOT_SAVED"
                    : "MODEL".equals(g.path("authorKind").asText()) ? "AI(" + basis + ")" : "TEMPLATE(" + basis + ")";
            dist.merge(cls, 1, Integer::sum);
            lines.add(String.join("|", row[0], row[1], row[3], cls, g.path("authorKind").asText("null"), basis,
                    chip(basis, g.path("authorKind").asText("null")),
                    g.path("evidence").findValuesAsText("title").toString(),
                    g.path("draft").isNull() ? "-" : Integer.toHexString(g.at("/draft/body").asText().hashCode()),
                    re.path("draftAuthorKind").asText("null"), re.path("draftAnswerBasis").asText("null"),
                    re.path("draftEvidence").findValuesAsText("title").toString(),
                    g.path("reviewStatus").asText("-"), re.path("draftReviewStatus").asText("-"),
                    re.at("/capabilities/canApprove").asText()));
            if ("NEEDS_REVIEW".equals(re.path("draftReviewStatus").asText())) {
                dist.merge("NEEDS_REVIEW", 1, Integer::sum);
            }
        }
        lines.add("distribution " + dist);
        java.nio.file.Files.write(java.nio.file.Path.of("build/review-same-reply-trace-final-b369.txt"), lines);
        System.out.println("B369-FINAL " + dist);
        // Same rows, same sources, same silent 05/08 and the same marker replies as B368's final table. B368 counted RV-02/03
        // as AI(GROUNDED) because every candidate was cited; the marker sentence draws on none of them, so B369 saves both
        // as 「리뷰만 참고」 with no citations. The marker replies to the three complaints (06, 07, 09) answer none of them.
        assertThat(dist).containsEntry("AI(THANKS_ONLY)", 7).doesNotContainKey("AI(GROUNDED)")
                .containsEntry("NOT_SAVED", 2).containsEntry("ALREADY_ANSWERED", 1).containsEntry("NEEDS_REVIEW", 3);
    }

    @Test
    void twoSameRatingReviewsWithTheirOwnEvidenceGetTheirOwnModelDraftAndCitations() throws Exception {
        // ★5 and ★5: one rating template between them. Each gets an evidence source of its own subject.
        silent = List.of();
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "보냉 시간", "body", "합성 보냉병은 보냉이 6시간 오래갑니다. 여름 출근길에도 시원하게 드실 수 있습니다."));
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "색상 안내", "body", "합성 보냉병 색상은 실물 색상과 사진이 똑같도록 자연광에서 촬영했습니다."));
        scripted = Map.of("SYN-RV-02", ACKNOWLEDGE.get("SYN-RV-02"), "SYN-RV-03", COLOR_FROM_EVIDENCE);
        cites = CITES;
        JsonNode cold = send(post(path("SYN-RV-02") + "/draft/generate"), null);
        JsonNode color = send(post(path("SYN-RV-03") + "/draft/generate"), null);
        for (JsonNode g : List.of(cold, color)) {
            assertThat(g.path("authorKind").asText()).isEqualTo("MODEL");
            assertThat(g.path("answerBasis").asText()).isEqualTo("GROUNDED");
            assertThat(g.path("evidence").size()).isPositive();
        }
        assertThat(cold.at("/draft/body").asText()).contains("6시간 보냉");
        assertThat(color.at("/draft/body").asText()).contains("자연광");
        String coldTitles = cold.path("evidence").findValuesAsText("title").toString();
        String colorTitles = color.path("evidence").findValuesAsText("title").toString();
        assertThat(coldTitles).contains("보냉 시간").doesNotContain("색상 안내");
        assertThat(colorTitles).contains("색상 안내").doesNotContain("보냉 시간");
        // Reopen reads the same, per review.
        assertThat(send(get(path("SYN-RV-02")), null).path("draftEvidence").findValuesAsText("title").toString())
                .isEqualTo(coldTitles);
        assertThat(send(get(path("SYN-RV-03")), null).path("draftEvidence").findValuesAsText("title").toString())
                .isEqualTo(colorTitles);
        System.out.println("B366-SAME-RATING cold=" + coldTitles + " color=" + colorTitles);
    }

    @Test
    void aSellerOrUnrecordedRowStoredAsGroundedKeepsItsStoredBasis() throws Exception {
        // Only RULE+GROUNDED with no citations is reinterpreted; nothing is guessed for a seller's or an unknown author.
        String sellerPath = path("SYN-RV-06");
        UUID sellerReview = UUID.fromString(refById.get("SYN-RV-06").substring("review:".length()));
        draftRows.saveAs(org, sellerReview, "user:legacy", "세척 팁 알려드릴게요.", 0,
                new ReviewReplyDraftService.Provenance("SELLER", null, "GROUNDED", "GROUNDED", null));
        JsonNode seller = send(get(sellerPath), null);
        assertThat(seller.path("draftAuthorKind").asText()).isEqualTo("SELLER");
        assertThat(seller.path("draftAnswerBasis").asText()).isEqualTo("GROUNDED");

        String nullPath = path("SYN-RV-07");
        UUID nullReview = UUID.fromString(refById.get("SYN-RV-07").substring("review:".length()));
        draftRows.saveAs(org, nullReview, "user:legacy", "무게 의견 감사합니다.", 0,
                new ReviewReplyDraftService.Provenance(null, null, "GROUNDED", "GROUNDED", null));
        JsonNode unrecorded = send(get(nullPath), null);
        assertThat(unrecorded.path("draftAuthorKind").isNull()).isTrue();
        assertThat(unrecorded.path("draftAnswerBasis").asText()).isEqualTo("GROUNDED");
    }

    @Test
    void aReviewTheExportSaysIsAlreadyAnsweredCannotBeDraftedOrApproved() throws Exception {
        String path = path("SYN-RV-10");
        JsonNode prep = send(get(path), null);
        assertThat(prep.path("channelReplyState").asText()).isEqualTo("ANSWERED");
        assertThat(prep.at("/capabilities/canSave").asBoolean()).isFalse();
        assertThat(prep.at("/capabilities/canApprove").asBoolean()).isFalse();
        send(post(accountPath + "/attention/items/" + refById.get("SYN-RV-10") + "/triage"),
                Map.of("commandId", UUID.randomUUID().toString(), "disposition", "RESPONSE_NEEDED"));
        var refused = mvc.perform(put(path + "/draft").header("Authorization", "Bearer " + token)
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("body", "감사합니다", "baseVersion", 0))))
                .andReturn().getResponse().getStatus();
        assertThat(refused).isEqualTo(409);
        assertThat(status(post(path + "/draft/generate"), null)).isEqualTo(409);
        assertThat(modelSaw).doesNotContain("SYN-RV-10");
    }

    private static String chip(String basis, String author) {
        if ("GROUNDED".equals(basis)) {
            return "근거 있음";
        }
        if ("THANKS_ONLY".equals(basis)) {
            return "리뷰만 참고";
        }
        return "null".equals(author) ? "-" : "기본 문구";
    }

    private int status(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, Object body)
            throws Exception {
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            req.contentType("application/json").content(json.writeValueAsBytes(body));
        }
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    private void evidenceForTheTwoPraiseRows() throws Exception {
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "보냉 시간", "body", "합성 보냉병은 보냉이 6시간 오래갑니다. 여름 출근길에도 시원하게 드실 수 있습니다."));
        send(post("/api/products/" + productId + "/knowledge/sources"), Map.of("sourceType", "DESCRIPTION",
                "title", "색상 안내", "body", "합성 보냉병 색상은 실물 색상과 사진이 똑같도록 자연광에서 촬영했습니다."));
    }

    /**
     * B368, same 10 rows and sources as {@link #traceFinal}, but the fake model answers each review with a hand-written
     * acknowledgement and nobody is silent: does the pre-save check let the replies the prompt asks for through, and
     * what does each review's 「후기 읽기」 line say? Fake model: path only, no quality claim.
     */
    @Test
    void traceAcknowledgementReplies() throws Exception {
        evidenceForTheTwoPraiseRows();
        silent = List.of();
        scripted = ACKNOWLEDGE;
        cites = Map.of("SYN-RV-02", CITES.get("SYN-RV-02"));
        List<String> lines = new ArrayList<>();
        lines.add("id|rating|class|chip|reading|body|reopen.author|reopen.basis|reopen.evidence|reopen.review");
        Map<String, Integer> dist = new java.util.TreeMap<>();
        java.util.Set<String> bodies = new java.util.HashSet<>();
        for (String[] row : ROWS) {
            if ("Y".equals(row[3])) {
                dist.merge("ALREADY_ANSWERED", 1, Integer::sum);
                lines.add(row[0] + "|" + row[1] + "|ALREADY_ANSWERED|-|-|-|-|-|-");
                continue;
            }
            JsonNode g = send(post(path(row[0]) + "/draft/generate"), null);
            JsonNode re = send(get(path(row[0])), null);
            String basis = g.path("answerBasis").asText("null");
            String cls = g.path("draft").isNull() ? "NOT_SAVED(" + g.path("unavailableMessage").asText() + ")"
                    : "AI(" + basis + ")";
            dist.merge(cls, 1, Integer::sum);
            bodies.add(g.at("/draft/body").asText());
            lines.add(String.join("|", row[0], row[1], cls, chip(basis, g.path("authorKind").asText("null")),
                    String.valueOf(readingSaw.get(row[0])), g.at("/draft/body").asText("-"),
                    re.path("draftAuthorKind").asText("null"), re.path("draftAnswerBasis").asText("null"),
                    re.path("draftEvidence").findValuesAsText("title").toString(),
                    re.path("draftReviewStatus").asText("-")));
            if ("NEEDS_REVIEW".equals(re.path("draftReviewStatus").asText())) {
                dist.merge("NEEDS_REVIEW", 1, Integer::sum);
            }
        }
        lines.add("distribution " + dist);
        java.nio.file.Files.write(java.nio.file.Path.of("build/review-same-reply-trace-acknowledge-b369.txt"), lines);
        lines.forEach(System.out::println);
        // B369: only RV-02's reply draws on a passage (6시간 보냉). B368 counted 4 grounded: RV-03/05/08 were cited with
        // every candidate while saying only what the customer said. Every acknowledgement answers its complaint.
        assertThat(dist).containsEntry("AI(GROUNDED)", 1).containsEntry("AI(THANKS_ONLY)", 8)
                .containsEntry("ALREADY_ANSWERED", 1).doesNotContainKey("NEEDS_REVIEW");
        assertThat(bodies).hasSize(9);
    }

    @Test
    void aHighRatingReviewWithPraiseAndAComplaintIsReadAsBothAndTheAnswerKeepsBoth() throws Exception {
        silent = List.of();
        scripted = ACKNOWLEDGE;
        // ★5 with evidence found (RV-05) and ★4 with none (RV-06): the rating is never what is read.
        JsonNode leak = send(post(path("SYN-RV-05") + "/draft/generate"), null);
        JsonNode wash = send(post(path("SYN-RV-06") + "/draft/generate"), null);
        assertThat(readingSaw.get("SYN-RV-05")).contains("만족한 점과 불편한 점이 함께")
                .contains("「뚜껑이 잘 안 닫혀서 물이 새요」").doesNotContain("배송은 빨랐는데」");
        assertThat(readingSaw.get("SYN-RV-06")).contains("만족한 점과 불편한 점이 함께").contains("「세척이 조금 불편하지만」");
        assertThat(leak.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(leak.at("/draft/body").asText()).contains("빨리 받으셨").contains("물이 새서");
        assertThat(wash.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(wash.path("answerBasis").asText()).isEqualTo("THANKS_ONLY");
        assertThat(wash.at("/draft/body").asText()).contains("보냉에 만족").contains("세척이 불편");

        // A short review is read as short; a plain one gets no line at all.
        send(post(path("SYN-RV-04") + "/draft/generate"), null);
        send(post(path("SYN-RV-01") + "/draft/generate"), null);
        assertThat(readingSaw.get("SYN-RV-04")).contains("짧은 후기");
        assertThat(readingSaw.get("SYN-RV-01")).isNull();
    }

    @Test
    void aRefusedClaimOrASilentModelLeavesTheSellersOwnVersionAsTheHead() throws Exception {
        String weight = path("SYN-RV-07");
        send(put(weight + "/draft"), Map.of("body", "무게 의견 감사합니다. 참고하겠습니다.", "baseVersion", 0));
        scripted = Map.of("SYN-RV-07", "생각보다 무겁게 느끼셨군요. 이 제품은 350g으로 가벼운 편입니다.");
        JsonNode refused = send(post(weight + "/draft/generate"), null);
        assertThat(refused.path("draft").isNull()).isTrue();
        assertThat(refused.path("unavailableMessage").asText()).contains("근거에 없는 수치").contains("초안은 바뀌지 않았습니다");
        JsonNode kept = send(get(weight), null);
        assertThat(kept.at("/draft/version").asInt()).isEqualTo(1);
        assertThat(kept.at("/draft/body").asText()).isEqualTo("무게 의견 감사합니다. 참고하겠습니다.");
        assertThat(kept.path("draftAuthorKind").asText()).isEqualTo("SELLER");

        String late = path("SYN-RV-09");
        send(put(late + "/draft"), Map.of("body", "늦어진 배송 죄송합니다.", "baseVersion", 0));
        silent = List.of("SYN-RV-09");
        assertThat(send(post(late + "/draft/generate"), null).path("draft").isNull()).isTrue();
        JsonNode stillSellers = send(get(late), null);
        assertThat(stillSellers.at("/draft/version").asInt()).isEqualTo(1);
        assertThat(stillSellers.path("draftAuthorKind").asText()).isEqualTo("SELLER");
    }

    /**
     * Regression of the EXISTING approval guards on an AI draft the seller then edits (B368 adds no approval policy):
     * the edit is the seller's version, approval binds the version the client names and refuses a stale one, and an
     * approved review cannot be regenerated. The edited text itself is not content-checked — that is existing policy.
     */
    @Test
    void anEditedAiDraftIsTheSellersAndApprovalBindsExactlyThatVersion() throws Exception {
        String path = path("SYN-RV-01");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        String edited = gen.at("/draft/body").asText() + " 다음에도 빠르게 보내 드리겠습니다.";
        send(put(path + "/draft"), Map.of("body", edited, "baseVersion", gen.at("/draft/version").asInt()));
        JsonNode saved = send(get(path), null);
        assertThat(saved.path("draftAuthorKind").asText()).isEqualTo("SELLER");
        int head = saved.at("/draft/version").asInt();

        assertThat(status(post(path + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", head - 1))).isEqualTo(409);
        assertThat(status(post(path + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", head))).isEqualTo(200);
        JsonNode approved = send(get(path), null);
        assertThat(approved.at("/approval/approvedVersion").asInt()).isEqualTo(head);
        assertThat(approved.at("/approval/approvedBody").asText()).isEqualTo(edited);
        assertThat(status(post(path + "/draft/generate"), null)).isEqualTo(409);
    }

    /**
     * B369 ②: a ★5 praise-and-complaint review answered with praise only. The draft is safe, so it is SAVED — and marked
     * 「검토 필요」 with the customer's own complaint as the reason; the mark survives a reopen and an identical regenerate,
     * the server refuses to approve it, and the seller's edit is what can be approved.
     */
    @Test
    void aSafeDraftThatSkipsTheComplaintIsMarkedForReviewUntilTheSellerEditsIt() throws Exception {
        silent = List.of();
        scripted = Map.of("SYN-RV-05", "빨리 받으셨다니 기쁩니다. 소중한 후기 감사합니다.");
        String path = path("SYN-RV-05");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(gen.path("reviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(gen.path("reviewReason").asText()).contains("「뚜껑이 잘 안 닫혀서 물이 새요」")
                .contains("고쳐 저장한 뒤 승인");
        int v = gen.at("/draft/version").asInt();

        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftReviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(reopened.path("draftReviewReason").asText()).isEqualTo(gen.path("reviewReason").asText());
        assertThat(reopened.at("/capabilities/canApprove").asBoolean()).isFalse();
        assertThat(reopened.at("/capabilities/canSave").asBoolean()).isTrue();

        var refused = mvc.perform(post(path + "/approval").header("Authorization", "Bearer " + token)
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("commandId",
                        UUID.randomUUID().toString(), "state", "APPROVED", "baseVersion", v)))).andReturn().getResponse();
        assertThat(refused.getStatus()).isEqualTo(409);
        assertThat(refused.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("다루지 않았습니다");
        assertThat(send(get(path), null).path("approval").isNull()).isTrue();

        JsonNode again = send(post(path + "/draft/generate"), null);
        assertThat(again.at("/draft/version").asInt()).as("identical text is not a new version").isEqualTo(v);
        assertThat(again.path("reviewStatus").asText()).isEqualTo("NEEDS_REVIEW");

        String edited = gen.at("/draft/body").asText() + " 뚜껑이 잘 닫히지 않아 물이 새서 많이 불편하셨겠어요. 죄송합니다.";
        send(put(path + "/draft"), Map.of("body", edited, "baseVersion", v));
        JsonNode afterEdit = send(get(path), null);
        assertThat(afterEdit.path("draftAuthorKind").asText()).isEqualTo("SELLER");
        assertThat(afterEdit.path("draftReviewStatus").isNull()).isTrue();
        assertThat(afterEdit.at("/capabilities/canApprove").asBoolean()).isTrue();
        int head = afterEdit.at("/draft/version").asInt();
        assertThat(status(post(path + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", head))).isEqualTo(200);
        JsonNode approved = send(get(path), null);
        assertThat(approved.at("/approval/approvedBody").asText()).isEqualTo(edited);
        assertThat(approved.path("draftReviewStatus").isNull()).isTrue();
    }

    /**
     * B369 ②: an AI draft the seller approved before the mark existed is their decision on that text — not re-marked —
     * and withdrawing it is never blocked; once withdrawn the mark applies and approving it again is refused.
     */
    @Test
    void anAiDraftApprovedBeforeTheMarkIsNotReMarkedAndCanStillBeWithdrawn() throws Exception {
        String path = path("SYN-RV-05");
        String ref = refById.get("SYN-RV-05");
        UUID reviewId = UUID.fromString(ref.substring("review:".length()));
        var saved = draftRows.saveAs(org, reviewId, "agent:legacy", "빨리 받으셨다니 기쁩니다. 감사합니다.", 0,
                new ReviewReplyDraftService.Provenance("MODEL", "legacy-model", "NO_LIBRARY", "THANKS_ONLY", null));
        approvalRows.decide(org, reviewId, ref, ReviewReplyApprovalState.APPROVED, saved.version(),
                saved.contentFingerprint(), UUID.randomUUID().toString(), "user:legacy");

        JsonNode approved = send(get(path), null);
        assertThat(approved.at("/approval/approvedVersion").asInt()).isEqualTo(saved.version());
        assertThat(approved.path("draftReviewStatus").isNull()).isTrue();

        assertThat(status(post(path + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "WITHDRAWN"))).isEqualTo(200);
        JsonNode withdrawn = send(get(path), null);
        assertThat(withdrawn.path("draftReviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(withdrawn.at("/capabilities/canApprove").asBoolean()).isFalse();
        assertThat(status(post(path + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", saved.version()))).isEqualTo(409);
    }

    /**
     * B370 through the app: a function that stopped, a surface that overheats, and a denied flaw — each review rewritten
     * in this test only. The fake model writes the reply; the server saves it as MODEL, marks it or not by the complaint
     * rule, and the approval endpoint refuses exactly the marked one. Fake model: path only, no quality claim.
     */
    @Test
    void functionFailureHeatAndDeniedFlawsGoThroughSaveAndApprovalByTheSameRule() throws Exception {
        silent = List.of();
        Map<String, String> rewrite = Map.of(
                "SYN-RV-04", "작동은 조용한데 사흘 만에 전원이 안 켜져요.",
                "SYN-RV-03", "색은 예쁜데 손잡이가 너무 뜨거워요.",
                "SYN-RV-01", "고장 없이 잘 쓰고 있어요.");
        for (Map.Entry<String, String> e : rewrite.entrySet()) {
            Review r = reviews.findById(UUID.fromString(refById.get(e.getKey()).substring("review:".length()))).orElseThrow();
            r.setBody(e.getValue());
            reviews.save(r);
        }
        byBody = Map.of(
                "전원이 안 켜져요", "조용하게 쓰셨다니 기쁩니다. 감사합니다.",
                "손잡이가 너무 뜨거워요", "색이 마음에 드셨다니 기쁩니다. 손잡이가 너무 뜨거워 놀라셨겠어요. 죄송합니다.",
                "고장 없이 잘 쓰고", "잘 쓰고 계신다니 기쁩니다. 감사합니다.");

        // A stopped function the reply skipped: saved, marked, refused — on the press, on reopen and at the server.
        String off = path("SYN-RV-04");
        JsonNode gen = send(post(off + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(gen.path("reviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(gen.path("reviewReason").asText()).contains("「사흘 만에 전원이 안 켜져요」");
        JsonNode reopened = send(get(off), null);
        assertThat(reopened.path("draftReviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(reopened.at("/capabilities/canApprove").asBoolean()).isFalse();
        assertThat(status(post(off + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", gen.at("/draft/version").asInt()))).isEqualTo(409);

        // Excess heat the reply names, and a denied flaw (no complaint): saved unmarked, approved.
        for (String id : List.of("SYN-RV-03", "SYN-RV-01")) {
            String p = path(id);
            JsonNode g = send(post(p + "/draft/generate"), null);
            assertThat(g.path("authorKind").asText()).as(id).isEqualTo("MODEL");
            assertThat(g.path("reviewStatus").isNull()).as(id).isTrue();
            JsonNode re = send(get(p), null);
            assertThat(re.path("draftReviewStatus").isNull()).as(id).isTrue();
            assertThat(re.at("/capabilities/canApprove").asBoolean()).as(id).isTrue();
            assertThat(status(post(p + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                    "state", "APPROVED", "baseVersion", g.at("/draft/version").asInt()))).as(id).isEqualTo(200);
        }
    }

    /**
     * B371 through the app, in pairs on ONE review: the fake model first writes a reply that skips the complaint, names a
     * different one, names only the thing, or apologizes in general beside a concrete complaint — saved, marked, still
     * marked on reopen, refused at the server — then the reply that names it, generated again over that head — a new
     * version, unmarked, approved. An intended stop is never marked; a stop right after switching on is. The prompt names
     * every complaint part. Fake model: path only, no quality claim.
     */
    @Test
    void pairsOnOneReviewTheReplyThatNamesTheComplaintPassesAndTheOneThatMissesItIsHeld() throws Exception {
        silent = List.of();
        Map<String, String> rewrite = Map.of(
                "SYN-RV-04", "쓰다가 자꾸 전원이 나가요.",
                "SYN-RV-03", "포장이 터졌어요.",
                "SYN-RV-07", "문제 없이 쓰진 못했어요. 버튼이 뻑뻑해요.",
                "SYN-RV-06", "배송이 늦었고 뚜껑이 헐거워요. 물도 새요.",
                "SYN-RV-01", "시간이 다 되면 자동으로 전원이 꺼져요. 편해요.",
                "SYN-RV-02", "선풍기는 예쁜데 켜면 바로 꺼져요.");
        for (Map.Entry<String, String> e : rewrite.entrySet()) {
            Review r = reviews.findById(UUID.fromString(refById.get(e.getKey()).substring("review:".length()))).orElseThrow();
            r.setBody(e.getValue());
            reviews.save(r);
        }
        // id, key in the review, the reply that misses (or names another / only the thing / sorry in general), the reply that names it.
        String[][] pairs = {
                {"SYN-RV-04", "자꾸 전원이 나가요", "배송이 늦어 불편하셨겠어요. 죄송합니다.",
                        "쓰시다가 전원이 자꾸 나가 불편하셨겠어요. 죄송합니다."},
                {"SYN-RV-03", "포장이 터졌어요", "포장을 뜯기 번거로우셨겠어요. 죄송합니다.", "포장이 터져 속상하셨겠어요. 죄송합니다."},
                {"SYN-RV-07", "버튼이 뻑뻑해요", "불편을 드려 죄송합니다.", "버튼이 뻑뻑해 불편하셨겠어요. 죄송합니다."},
                {"SYN-RV-06", "물도 새요", "배송이 늦고 뚜껑이 헐거워 불편하셨겠어요. 죄송합니다.",
                        "배송이 늦고 뚜껑이 헐거운 데다 물까지 새서 불편하셨겠어요. 죄송합니다."}};
        List<String> lines = new ArrayList<>();
        for (String[] pair : pairs) {
            String p = path(pair[0]);
            byBody = Map.of(pair[1], pair[2]);
            JsonNode bad = send(post(p + "/draft/generate"), null);
            assertThat(bad.path("authorKind").asText()).as(pair[0]).isEqualTo("MODEL");
            assertThat(bad.path("reviewStatus").asText()).as(pair[0]).isEqualTo("NEEDS_REVIEW");
            JsonNode badReopen = send(get(p), null);
            assertThat(badReopen.path("draftReviewStatus").asText()).as(pair[0]).isEqualTo("NEEDS_REVIEW");
            assertThat(badReopen.at("/capabilities/canApprove").asBoolean()).as(pair[0]).isFalse();
            int badVersion = bad.at("/draft/version").asInt();
            assertThat(status(post(p + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                    "state", "APPROVED", "baseVersion", badVersion))).as(pair[0]).isEqualTo(409);

            byBody = Map.of(pair[1], pair[3]);
            JsonNode good = send(post(p + "/draft/generate"), null);
            assertThat(good.path("authorKind").asText()).as(pair[0]).isEqualTo("MODEL");
            assertThat(good.at("/draft/version").asInt()).as(pair[0]).isGreaterThan(badVersion);
            assertThat(good.path("reviewStatus").isNull()).as(pair[0]).isTrue();
            JsonNode goodReopen = send(get(p), null);
            assertThat(goodReopen.path("draftReviewStatus").isNull()).as(pair[0]).isTrue();
            assertThat(goodReopen.at("/capabilities/canApprove").asBoolean()).as(pair[0]).isTrue();
            assertThat(status(post(p + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                    "state", "APPROVED", "baseVersion", good.at("/draft/version").asInt()))).as(pair[0]).isEqualTo(200);
            lines.add(pair[0] + "|bad v" + badVersion + " " + bad.path("reviewReason").asText() + "|good v"
                    + good.at("/draft/version").asInt() + " unmarked, 200");
        }
        // The prompt quoted all three parts of the three-complaint review, and said so.
        assertThat(readingSaw.get("body:물도 새요")).contains("「배송이 늦었고」").contains("「뚜껑이 헐거워요」")
                .contains("「물도 새요」").contains("3곳");

        // An intended stop is no complaint; a stop right after switching on is one.
        byBody = Map.of("시간이 다 되면", "감사합니다.");
        JsonNode timer = send(post(path("SYN-RV-01") + "/draft/generate"), null);
        assertThat(timer.path("reviewStatus").isNull()).isTrue();
        assertThat(status(post(path("SYN-RV-01") + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", timer.at("/draft/version").asInt()))).isEqualTo(200);
        byBody = Map.of("켜면 바로 꺼져요", "예쁘다니 기쁩니다.");
        JsonNode off = send(post(path("SYN-RV-02") + "/draft/generate"), null);
        assertThat(off.path("reviewStatus").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(off.path("reviewReason").asText()).contains("「켜면 바로 꺼져요」");
        assertThat(status(post(path("SYN-RV-02") + "/approval"), Map.of("commandId", UUID.randomUUID().toString(),
                "state", "APPROVED", "baseVersion", off.at("/draft/version").asInt()))).isEqualTo(409);
        lines.add("SYN-RV-01 timer unmarked 200 | SYN-RV-02 " + off.path("reviewReason").asText() + " 409");
        java.nio.file.Files.write(java.nio.file.Path.of("build/review-b371-pairs.txt"), lines);
    }

    /** B369 ②: the mark is never a way around the claim check — a draft that also asserts an order state is not saved. */
    @Test
    void aDraftThatSkipsTheComplaintAndAssertsAnOrderStateIsNotSavedAtAll() throws Exception {
        silent = List.of();
        scripted = Map.of("SYN-RV-05", "빨리 받으셨다니 기쁩니다. 주문하신 상품은 이미 배송 완료로 처리되었습니다.");
        String path = path("SYN-RV-05");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("draft").isNull()).isTrue();
        assertThat(gen.path("reviewStatus").isNull()).isTrue();
        assertThat(send(get(path), null).path("draft").isNull()).isTrue();
    }

    /**
     * B369 ③: a citation the reply only overlaps by the customer's own word (「보냉」) grounds nothing — 「리뷰만 참고」, no
     * citations, on the press and on reopen. The same passage cited for a figure the reply states (6시간) is kept, alone.
     */
    @Test
    void aCitationOnlyTheReviewsOwnWordsOverlapIsNotAGround() throws Exception {
        evidenceForTheTwoPraiseRows();
        silent = List.of();
        cites = CITES;
        scripted = Map.of("SYN-RV-02", "보냉이 오래가 만족하셨다니 기쁩니다. 소중한 후기 감사합니다.");
        String path = path("SYN-RV-02");
        JsonNode gen = send(post(path + "/draft/generate"), null);
        assertThat(gen.path("authorKind").asText()).isEqualTo("MODEL");
        assertThat(gen.path("answerBasis").asText()).isEqualTo("THANKS_ONLY");
        assertThat(gen.path("evidence").size()).isZero();
        JsonNode reopened = send(get(path), null);
        assertThat(reopened.path("draftAnswerBasis").asText()).isEqualTo("THANKS_ONLY");
        assertThat(reopened.path("draftEvidence").size()).isZero();
        assertThat(reopened.path("draftAnswerBasisNote").asText()).contains("리뷰 내용만");

        scripted = Map.of("SYN-RV-02", ACKNOWLEDGE.get("SYN-RV-02"));
        JsonNode grounded = send(post(path + "/draft/generate"), null);
        assertThat(grounded.path("answerBasis").asText()).isEqualTo("GROUNDED");
        assertThat(grounded.path("evidence").findValuesAsText("title")).containsExactly("보냉 시간");
        assertThat(send(get(path), null).path("draftEvidence").findValuesAsText("title")).containsExactly("보냉 시간");
    }

    // ----------------------------------------------------------------------------------------------------------- //

    private byte[] xlsx() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Sheet0");
            String[] cols = {"리뷰글번호", "상품번호", "상품명", "구매자평점", "리뷰상세내용", "리뷰등록일", "답글여부"};
            Row header = sheet.createRow(0);
            for (int i = 0; i < cols.length; i++) {
                header.createCell(i).setCellValue(cols[i]);
            }
            for (int i = 0; i < ROWS.length; i++) {
                Row r = sheet.createRow(i + 1);
                String[] v = {ROWS[i][0], "SYN-7301", "합성 보냉병", ROWS[i][1], ROWS[i][2], "2026.12.0" + (1 + i % 9) + ".",
                        ROWS[i][3]};
                for (int c = 0; c < v.length; c++) {
                    r.createCell(c).setCellValue(v[c]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private JsonNode send(MockHttpServletRequestBuilder request, Object body) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.contentType("application/json").content(json.writeValueAsBytes(body));
        }
        var result = mvc.perform(request).andReturn();
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as(result.getRequest().getRequestURI() + " " + text)
                .isBetween(200, 299);
        return text.isBlank() ? json.createObjectNode() : json.readTree(text);
    }
}
