package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

// 개념 단위 실험의 개념 계획 — 세 갈래(클러스터링·시멘틱·LLM 분할)가 분할 방식은 달라도 결과는 이 한 모양으로 낸다.
// concepts: 최종(병합 후) 개념 목록, 1-base index 가 문항의 conceptIndex 와 meta.concepts 번호. fragments 는 근거 조각(0-base).
// groups: 생성 호출 단위 — 조각 묶음과 담당 개념. 한 개념은 한 그룹에만 속한다(병합으로 여러 그룹에 걸치면 조각 수가 큰 그룹이 대표).
// 관측 함수(커버리지·연결 오류·정답 중복)는 순수 함수로 여기 둔다 — 파이프라인·UI·비교 스크립트가 같은 정의를 쓰게.
public record ConceptPlan(List<Concept> concepts, List<ConceptGroup> groups) {

    public ConceptPlan {
        concepts = List.copyOf(concepts);
        groups = List.copyOf(groups);
        for (int i = 0; i < concepts.size(); i++) {
            if (concepts.get(i).index() != i + 1) {
                throw new IllegalArgumentException("개념 번호는 1부터 빈틈없이 이어져야 한다: " + concepts.get(i).index());
            }
        }
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).index() != i + 1) {
                throw new IllegalArgumentException("그룹 번호는 1부터 빈틈없이 이어져야 한다: " + groups.get(i).index());
            }
        }
    }

    // mergedFrom: 전역 병합으로 합쳐진 병합 전 개념 번호들(1-base), 병합이 없었으면 빈 목록
    public record Concept(int index, String name, String definition, List<Integer> fragments, int group,
                          List<Integer> mergedFrom) {
        public Concept {
            fragments = List.copyOf(fragments);
            mergedFrom = List.copyOf(mergedFrom);
        }
    }

    public record ConceptGroup(int index, List<Integer> fragments, List<Integer> concepts) {
        public ConceptGroup {
            fragments = List.copyOf(fragments);
            concepts = List.copyOf(concepts);
        }
    }

    // MISSING: 문항에 개념 번호가 없음 / UNKNOWN: 목록에 없는 번호 / OUT_OF_GROUP: 있는 개념이지만 이 호출의 담당이 아님
    public enum LinkError { MISSING, UNKNOWN, OUT_OF_GROUP }

    public record Coverage(List<Integer> withQuiz, List<Integer> without) {
    }

    public Concept concept(int index) {
        if (index < 1 || index > concepts.size()) {
            throw new IllegalArgumentException("없는 개념 번호: " + index);
        }
        return concepts.get(index - 1);
    }

    public ConceptGroup group(int index) {
        if (index < 1 || index > groups.size()) {
            throw new IllegalArgumentException("없는 그룹 번호: " + index);
        }
        return groups.get(index - 1);
    }

    // 그룹 groupIndex 의 생성 호출이 돌려준 conceptIndex 의 연결 오류 — 정상이면 null
    public LinkError linkError(int groupIndex, Integer conceptIndex) {
        if (conceptIndex == null) {
            return LinkError.MISSING;
        }
        if (conceptIndex < 1 || conceptIndex > concepts.size()) {
            return LinkError.UNKNOWN;
        }
        return group(groupIndex).concepts().contains(conceptIndex) ? null : LinkError.OUT_OF_GROUP;
    }

    // 문항들의 conceptIndex(null·범위 밖 포함) → 문항이 하나라도 붙은 개념과 하나도 안 붙은 개념(둘 다 번호 오름차순)
    public Coverage coverage(List<Integer> quizConceptIndexes) {
        TreeSet<Integer> covered = new TreeSet<>();
        for (Integer index : quizConceptIndexes) {
            if (index != null && index >= 1 && index <= concepts.size()) {
                covered.add(index);
            }
        }
        List<Integer> without = new ArrayList<>();
        for (Concept concept : concepts) {
            if (!covered.contains(concept.index())) {
                without.add(concept.index());
            }
        }
        return new Coverage(List.copyOf(covered), List.copyOf(without));
    }

    // 정답 문자열을 정규화(소문자·공백·괄호 안·구두점 제거)해 같은 정답을 가진 문항 인덱스 묶음(2개 이상만) — 첫 등장 순
    public static List<List<Integer>> answerDuplicates(List<String> answers) {
        Map<String, List<Integer>> byAnswer = new LinkedHashMap<>();
        for (int i = 0; i < answers.size(); i++) {
            String key = normalizeAnswer(answers.get(i));
            if (key.isEmpty()) {
                continue;
            }
            byAnswer.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        return byAnswer.values().stream().filter(group -> group.size() > 1).map(List::copyOf).toList();
    }

    public static String normalizeAnswer(String answer) {
        if (answer == null) {
            return "";
        }
        return answer.toLowerCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)|（[^）]*）", "")
                .replaceAll("[\\s\\p{Punct}·…]+", "");
    }

    // 조각 인덱스들 → 출처 청크 인덱스(중복 없이 오름차순). Provenance.scattered·Group.chunks 투영용
    public static List<Integer> chunksOf(List<Integer> fragmentIndexes, List<FragmentSplitter.Fragment> fragments) {
        TreeSet<Integer> chunks = new TreeSet<>();
        for (int index : fragmentIndexes) {
            chunks.add(fragments.get(index).chunkIndex());
        }
        return List.copyOf(chunks);
    }
}
