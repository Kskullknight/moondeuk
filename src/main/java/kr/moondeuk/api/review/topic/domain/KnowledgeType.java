package kr.moondeuk.api.review.topic.domain;

// 주제(청크)의 지식 유형 5종(DEV-626) + 단어장(VOCAB, DEV-658). DB 컬럼 topic.knowledge_type varchar(20) — 상수 이름은 20자 이내로 유지한다.
public enum KnowledgeType {
    /** 팩트 / 매핑형 (Fact & Taxonomy) — 용어·분류·대응 관계. */
    FACT,
    /** 절차 / 메커니즘형 (Process & Workflow) — 순서·흐름·동작 원리. */
    PROCESS,
    /** 규정 / 조건 / 기준형 (Rule & Threshold) — 요건·예외·임계값. */
    RULE,
    /** 원리 / 계산 / 수식형 (Quantitative & Analytical) — 공식·산출·해석. */
    QUANTITATIVE,
    /** 시나리오 / 트러블슈팅형 (Scenario & Case Study) — 상황 판단·사례. */
    SCENARIO,
    /** 단어장형 (Vocabulary) — 단어·숙어와 뜻의 대응표(DEV-658). 개념·생성·필터 LLM 없이 파싱·템플릿 문항. */
    VOCAB
}
