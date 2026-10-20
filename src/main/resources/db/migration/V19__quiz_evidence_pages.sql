-- DEV-628 — 퀴즈 근거 쪽수. 단계 생성 파이프라인이 EvidenceLocator 로 찾은 쪽수를 저장한다(모델에게 묻지 않는다).
--   * 형식: 오름차순 쪽수를 쉼표로 이은 문자열("3,4"). 쪽수는 청크 문장 수를 넘지 않아 1000자 안.
--   * NULL = 단계 파이프라인 외 경로·이 컬럼 도입 전 행(리포트 메타 없음). 빈 문자열 = 단계 경로지만 쪽 정보가 없는 자료(md·txt).
--   * NULL 허용 — 블루/그린 배포 창에서 구버전(blue)이 구 컬럼 목록으로 INSERT 하기 때문. backfill 없음.
--   * 끝에 NULL 컬럼 추가 = INSTANT(메타데이터만). V18 과 같은 패턴.
ALTER TABLE `quiz`
  ADD COLUMN `evidence_pages` varchar(1000) NULL,
  ALGORITHM=INSTANT;
