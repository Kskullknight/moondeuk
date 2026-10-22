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

    // 단계 파이프라인 개념 추출 — CONCEPT_SCHEMA 에 청크(주제) 제목을 더한다(DEV-627, topic.title). 운영 클러스터 경로가
    // CONCEPT_SCHEMA 를 그대로 쓰므로 따로 둔다
    public static final String STAGED_CONCEPT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "title": {"type": "string", "description": "이 문서(청크)의 주제를 나타내는 짧은 제목 (30자 이내)"},
                "learningGoal": {"type": "string", "description": "학습 목표·핵심 주제 요약 (500자 이내)"},
                "concepts": {
                  "type": "array",
                  "items": {"type": "string", "description": "핵심 개념 하나 — '개념명: 한 줄 정의'"}
                }
              },
              "required": ["title", "learningGoal", "concepts"],
              "additionalProperties": false
            }
            """;

    // 단계 파이프라인 청크 지식 유형 분류(DEV-630) — knowledgeType 은 KnowledgeType 상수(5종 + VOCAB, DEV-658) enum 으로 묶어 범위 밖 값을 막는다.
    public static final String STAGED_ROUTE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "knowledgeType": {"type": "string", "enum": ["FACT", "PROCESS", "RULE", "QUANTITATIVE", "SCENARIO", "VOCAB"],
                                  "description": "이 문서 조각의 지식 유형"},
                "reason": {"type": "string", "description": "그 유형을 고른 근거 한 문장"}
              },
              "required": ["knowledgeType", "reason"],
              "additionalProperties": false
            }
            """;

    // 개념 단위 생성 실험(워크벤치) — 문항마다 담당 개념 번호(conceptIndex, 지시문의 [n] 번호)를 함께 받는다.
    // 운영 QUIZZES_SCHEMA 와 분리해 둔다 — 운영 생성 경로는 건드리지 않는다. 개수 제약 키워드는 Bedrock 이 거부하므로 프롬프트로만.
    public static final String QUIZZES_WITH_CONCEPT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "quizzes": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "conceptIndex": {"type": "integer", "description": "이 문항이 묻는 개념의 번호. 지시문의 [n] 번호 중 하나"},
                      "question": {"type": "string", "description": "보기 없이 단답형으로 답할 수 있는 질문. '다음 중', '옳은 것은', '고르시오' 같은 보기 의존형·전제형 표현 금지"},
                      "answer": {"type": "string", "description": "정답. choices 중 정확히 하나와 완전히 동일한 문자열"},
                      "choices": {
                        "type": "array",
                        "description": "객관식 보기 정확히 4개. 정확히 하나가 answer 와 동일해야 하며 나머지 3개는 서로 겹치지 않는 오답",
                        "items": {"type": "string"}
                      },
                      "negative": {"type": "boolean", "description": "부정형 문항('~이 아닌 것은?')이면 true, 긍정문 단답형이면 false"}
                    },
                    "required": ["conceptIndex", "question", "answer", "choices", "negative"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["quizzes"],
              "additionalProperties": false
            }
            """;

    // 워크벤치 단계 파이프라인 생성 — QUIZZES_WITH_CONCEPT_SCHEMA 에 근거 원문(evidence)을 더한다. 쪽수는 모델에게 묻지 않고 코드가
    // evidence 를 청크 문장에서 찾아 붙인다(EvidenceLocator). 운영 생성 경로는 쓰지 않는다.
    public static final String QUIZZES_WITH_EVIDENCE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "quizzes": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "conceptIndex": {"type": "integer", "description": "이 문항이 묻는 개념의 번호. 지시문의 [n] 번호 중 하나"},
                      "question": {"type": "string", "description": "보기 없이 단답형으로 답할 수 있는 질문. '다음 중', '옳은 것은', '고르시오' 같은 보기 의존형·전제형 표현 금지"},
                      "answer": {"type": "string", "description": "정답. choices 중 정확히 하나와 완전히 동일한 문자열"},
                      "choices": {
                        "type": "array",
                        "description": "객관식 보기 정확히 4개. 정확히 하나가 answer 와 동일해야 하며 나머지 3개는 서로 겹치지 않는 오답",
                        "items": {"type": "string"}
                      },
                      "negative": {"type": "boolean", "description": "부정형 문항('~이 아닌 것은?')이면 true, 긍정문 단답형이면 false"},
                      "evidence": {"type": "string", "description": "정답의 근거가 된 학습 자료 문장 1~2개. 고치거나 요약하지 않고 자료에 적힌 그대로 옮긴다"}
                    },
                    "required": ["conceptIndex", "question", "answer", "choices", "negative", "evidence"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["quizzes"],
              "additionalProperties": false
            }
            """;

    // 개념 단위 생성 실험 — 과생성 문항의 규칙 판정 응답. quiz 는 프롬프트의 [문항 n] 번호(1-base), rule 은 QuizRule 이름
    // (OVERFLOW 는 코드 전용이라 제외). 위반이 없는 문항도 빈 violations 로 돌려받아 "봤는데 문제없음" 과 "응답 누락" 을 가른다.
    public static final String QUIZ_VERDICTS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "verdicts": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "quiz": {"type": "integer", "description": "판정한 문항 번호([문항 n] 의 n)"},
                      "violations": {
                        "type": "array",
                        "description": "이 문항이 어긴 규칙들. 없으면 빈 배열",
                        "items": {
                          "type": "object",
                          "properties": {
                            "rule": {"type": "string", "enum": ["Q1", "Q2", "Q3", "Q4", "Q5", "Q6", "A1", "A2", "A3", "A4", "A5", "A6", "A7", "X1", "X2", "N1"], "description": "규칙표의 ID"},
                            "reason": {"type": "string", "description": "무엇이 어떻게 어겼는지 한 줄. 자료·보기 번호를 들어 구체적으로"}
                          },
                          "required": ["rule", "reason"],
                          "additionalProperties": false
                        }
                      }
                    },
                    "required": ["quiz", "violations"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["verdicts"],
              "additionalProperties": false
            }
            """;

    // 개념 단위 생성 실험(워크벤치) — 구간별 지식 노드 추출. 노드 = 정의(summary) + 동작 메커니즘 + 조건/트레이드오프가 결합된
    // 완결 지식 단위. 벤더 구조화 출력은 루트가 객체여야 하므로 배열을 nodes 로 감싼다. 개수 제약은 프롬프트(최대 N개)로만.
    public static final String CONCEPT_NODE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "nodes": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "title": {"type": "string", "description": "지식 노드 제목. 단일 명사가 아니라 완결된 지식 단위를 가리키는 명사구"},
                      "summary": {"type": "string", "description": "노드의 정의와 핵심 내용 요약 (2~3문장)"},
                      "key_mechanisms": {"type": "array", "items": {"type": "string"}, "description": "동작 메커니즘·절차·원리. 항목마다 한 문장"},
                      "trade_offs": {"type": "array", "items": {"type": "string"}, "description": "성립 조건·한계·트레이드오프·연관 용어와의 구별. 항목마다 한 문장"}
                    },
                    "required": ["title", "summary", "key_mechanisms", "trade_offs"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["nodes"],
              "additionalProperties": false
            }
            """;

    // 개념 단위 생성 실험 — 구간별로 뽑은 개념 목록을 전역에서 같은 개념끼리 묶는 병합 응답. members 는 입력 목록의 1-base 번호.
    public static final String CONCEPT_MERGE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "groups": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "name": {"type": "string", "description": "묶인 개념의 대표 이름"},
                      "definition": {"type": "string", "description": "대표 한 줄 정의"},
                      "members": {"type": "array", "items": {"type": "integer"}, "description": "같은 개념으로 묶인 입력 개념 번호들(1-base). 다른 개념과 겹치지 않는다"}
                    },
                    "required": ["name", "definition", "members"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["groups"],
              "additionalProperties": false
            }
            """;

    // 개념 단위 생성 실험 — LLM 개념 분할: 번호 붙인 조각 전문을 읽고 개념마다 근거 조각 번호(1-base)를 함께 돌려받는다.
    public static final String CONCEPT_SEGMENTATION_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "learningGoal": {"type": "string", "description": "학습 목표·핵심 주제 요약 (500자 이내)"},
                "concepts": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "name": {"type": "string", "description": "개념명"},
                      "definition": {"type": "string", "description": "한 줄 정의"},
                      "fragments": {"type": "array", "items": {"type": "integer"}, "description": "이 개념을 설명하는 조각 번호들([n] 의 n, 1-base)"}
                    },
                    "required": ["name", "definition", "fragments"],
                    "additionalProperties": false
                  }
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

    // 단계 파이프라인(워크벤치 staged) — 생성 문항을 자료에 비춰 남길지(keep) 판정하는 LLM 필터 응답. quiz 는 프롬프트의
    // [문항 n] 번호(1-base). 응답에 없는 문항은 코드가 keep(fail-open)으로 둔다. 배열 제약 키워드는 Bedrock 이 거부하므로 없음.
    public static final String QUIZ_FILTER_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "verdicts": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "quiz": {"type": "integer", "description": "판정한 문항 번호([문항 n] 의 n)"},
                      "keep": {"type": "boolean", "description": "자료에 근거해 남길 문항이면 true, 버릴 문항이면 false"},
                      "reason": {"type": "string", "description": "판정 사유 한 줄. 어느 보기·어느 자료 내용 때문인지 구체적으로"},
                      "score": {"type": "integer", "description": "문항 품질 점수 0~100 — 자료 근거의 명확성·정답 유일성·오답의 명백성·개념 핵심 적합도. 탈락 문항도 매긴다"}
                    },
                    "required": ["quiz", "keep", "reason", "score"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["verdicts"],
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

    // 워크벤치 단계 파이프라인 전사 — TRANSCRIPTION_SCHEMA 에 페이지 번호(page)를 더한다. 모델이 빈 페이지 항목을 빼먹어도 쪽수가
    // 밀리지 않게 항목마다 첨부 PDF 안 번호를 직접 받는다. 운영 전사(transcribeDocument)는 쓰지 않는다.
    public static final String TRANSCRIPTION_PAGED_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "pages": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "page": {"type": "integer", "description": "첨부한 PDF 안에서 이 페이지의 번호(1부터). 빈 페이지도 번호를 건너뛰지 않는다"},
                      "state": {"type": "string", "enum": ["SUCCESS", "UNREADABLE", "NO_CONTENT"], "description": "SUCCESS: 전사함 / UNREADABLE: 흐림·회전·저해상도로 글자를 알아볼 수 없음 / NO_CONTENT: 글·그림이 없는 빈 페이지·간지·인사 슬라이드"},
                      "content": {"type": "string", "description": "SUCCESS 면 페이지에 적힌 내용의 마크다운 전사, 아니면 빈 문자열"}
                    },
                    "required": ["page", "state", "content"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["pages"],
              "additionalProperties": false
            }
            """;

}
