package kr.moondeuk.api.review.generation.application.staged;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// 트랙별 단계 프롬프트 기본값(DEV-630) — PROCESS 는 현행 단계 파일(staged-concept-system·user, staged-generate-user)을 그대로 쓴다.
// 사본을 두지 않아 라우터 off·PROCESS 폴백이 현행 동작과 같다. 나머지 트랙은 prompts/staged-track/<트랙>-*.st.
// route(분류) 프롬프트는 staged-route-system·user. VOCAB(DEV-658)은 단어·뜻 LLM 폴백용 개념 프롬프트(staged-track/vocab-*)만 쓴다. 필터 조정: 질문 55자(Q1)는 계산·상황 트랙에서 빼고, 계산 트랙의 Q4 는
// 비유 용어 금지(DEV-654)를 남긴 채 예시 수치 금지만 뺀 문구로 바꾼다 — 계산 문항은 수치를 물어야 하기 때문.
@Component
public class TrackPromptDefaults {

    private final Map<KnowledgeType, KnowledgeTrackPrompts> tracks = new EnumMap<>(KnowledgeType.class);
    private final String routeSystem;
    private final String routeUser;

    public TrackPromptDefaults(ResourceLoader resourceLoader) {
        tracks.put(KnowledgeType.PROCESS, new KnowledgeTrackPrompts(
                read(resourceLoader, "staged-concept-system.st"),
                read(resourceLoader, "staged-concept-user.st"),
                read(resourceLoader, "staged-generate-user.st"),
                Set.of(), Map.of()));
        tracks.put(KnowledgeType.FACT, track(resourceLoader, "fact", Set.of(), Map.of()));
        tracks.put(KnowledgeType.RULE, track(resourceLoader, "rule", Set.of(), Map.of()));
        tracks.put(KnowledgeType.QUANTITATIVE, track(resourceLoader, "quantitative", Set.of("Q1"),
                Map.of("Q4", read(resourceLoader, "staged-track/quantitative-filter-q4.st").strip())));
        tracks.put(KnowledgeType.SCENARIO, track(resourceLoader, "scenario", Set.of("Q1"), Map.of()));
        // VOCAB 은 생성·필터를 돌지 않는다(템플릿 문항). 개념 프롬프트는 파싱 실패 청크의 LLM 폴백(단어: 뜻 쌍 추출)용,
        // 생성 프롬프트는 쓰이지 않지만 묶음 모양을 맞추려고 FACT 것을 둔다
        tracks.put(KnowledgeType.VOCAB, new KnowledgeTrackPrompts(
                read(resourceLoader, "staged-track/vocab-concept-system.st"),
                read(resourceLoader, "staged-track/vocab-concept-user.st"),
                read(resourceLoader, "staged-track/fact-generate-user.st"),
                Set.of(), Map.of()));
        this.routeSystem = read(resourceLoader, "staged-route-system.st");
        this.routeUser = read(resourceLoader, "staged-route-user.st");
    }

    public KnowledgeTrackPrompts of(KnowledgeType type) {
        return tracks.get(type);
    }

    public String routeSystem() {
        return routeSystem;
    }

    public String routeUser() {
        return routeUser;
    }

    private static KnowledgeTrackPrompts track(ResourceLoader loader, String name, Set<String> excluded,
                                               Map<String, String> overrides) {
        return new KnowledgeTrackPrompts(
                read(loader, "staged-track/" + name + "-concept-system.st"),
                read(loader, "staged-track/" + name + "-concept-user.st"),
                read(loader, "staged-track/" + name + "-generate-user.st"),
                excluded, overrides);
    }

    private static String read(ResourceLoader loader, String path) {
        try {
            return loader.getResource("classpath:prompts/" + path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("트랙 프롬프트 템플릿을 읽을 수 없습니다: " + path, e);
        }
    }
}
