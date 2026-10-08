package kr.moondeuk.api.review.generation.infrastructure.ai;

// 구조화 출력 JSON 스키마 — Bedrock(constrained decoding)과 OpenAI(strict json_schema)가 같은 문자열을 쓴다.
// 두 벤더 모두 additionalProperties:false·required 전부 명시가 필요하고, Bedrock 은 minItems/maxItems 를 400 으로 거부한다.
public final class LlmSchemas {

    private LlmSchemas() {
    }

    // Bedrock 네이티브 구조화 출력(constrained decoding)용 스키마. Claude 4.5 계열 이상에서만 지원된다.
    // s3Location 문서 참조는 Nova 전용이라 문서는 S3에서 바이트로 내려받아 첨부한다.
    // minItems/maxItems 등 배열 제약 키워드는 Bedrock 구조화 출력이 400으로 거부한다 —
    // 개수 제약은 프롬프트(정확히 4개·최대 30문제) + sanitize 후처리로 강제한다.
    public static final String QUIZZES_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "quizzes": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "question": {"type": "string", "description": "보기 없이 단답형으로 답할 수 있는 질문. '다음 중', '옳은 것은', '고르시오' 같은 보기 의존형·전제형 표현 금지"},
                      "answer": {"type": "string", "description": "정답. choices 중 정확히 하나와 완전히 동일한 문자열"},
                      "choices": {
                        "type": "array",
                        "description": "객관식 보기 정확히 4개. 정확히 하나가 answer 와 동일해야 하며 나머지 3개는 서로 겹치지 않는 오답",
                        "items": {"type": "string"}
                      }
                    },
                    "required": ["question", "answer", "choices"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["quizzes"],
              "additionalProperties": false
            }
            """;

    // 폴더 제목 생성(DEV-567) — 제목 하나 응답 스키마. 길이 제약은 프롬프트 + FolderNamingPolicy 절단으로 강제한다.
    public static final String FOLDER_TITLE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "title": {"type": "string", "description": "자료 주제를 요약한 간결한 명사구 제목 (15자 내외, 최대 30자)"}
              },
              "required": ["title"],
              "additionalProperties": false
            }
            """;

    // 클러스터 실험(DEV-417) — 학습 목표·핵심 개념 목록 추출 응답 스키마
    public static final String CONCEPT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "learningGoal": {"type": "string", "description": "학습 목표·핵심 주제 요약 (500자 이내)"},
                "concepts": {
                  "type": "array",
                  "items": {"type": "string", "description": "핵심 개념 하나 — '개념명: 한 줄 정의'"}
                }
              },
              "required": ["learningGoal", "concepts"],
              "additionalProperties": false
            }
            """;

    // DEV-415 적층 실험 — 세그먼트별 출제 키워드 배분 응답 스키마 (segment는 1부터 시작하는 번호)
    public static final String IMPORTANCE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "segments": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "segment": {"type": "integer", "description": "1부터 시작하는 세그먼트 번호"},
                      "weight": {"type": "integer", "description": "출제 중요도 0~10 (0이면 출제 안 함)"},
                      "reason": {"type": "string", "description": "판단 근거 한 줄"}
                    },
                    "required": ["segment", "weight", "reason"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["segments"],
              "additionalProperties": false
            }
            """;

    // 전사(DEV-597) — 전사 창의 페이지마다 상태·내용 한 쌍. 페이지 번호는 두지 않고 배열 순서로 대응한다.
    // 개수 상한은 프롬프트(최대 n개)로만 알린다 — 배열 제약 키워드는 Bedrock 이 거부한다.
    public static final String TRANSCRIPTION_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "pages": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "state": {"type": "string", "enum": ["SUCCESS", "UNREADABLE", "NO_CONTENT"], "description": "SUCCESS: 전사함 / UNREADABLE: 흐림·회전·저해상도로 글자를 알아볼 수 없음 / NO_CONTENT: 글·그림이 없는 빈 페이지·간지·인사 슬라이드"},
                      "content": {"type": "string", "description": "SUCCESS 면 페이지에 적힌 내용의 마크다운 전사, 아니면 빈 문자열"}
                    },
                    "required": ["state", "content"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["pages"],
              "additionalProperties": false
            }
            """;

}
