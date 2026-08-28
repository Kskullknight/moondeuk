-- 구독 한도 리셋 기준을 KST 달력 월에서 결제 주기로 변경(약관 제5조의2② — 결제일에 회수 후 갱신).
-- 키는 그 기간의 구독 만료 시각(epoch millis 문자열). 기존 'yyyy-MM' 행은 새 키와 매칭되지 않는
-- 죽은 데이터라 비운다(유료 출시 전 dev 사용량뿐).
DELETE FROM generation_usage;
ALTER TABLE generation_usage CHANGE usage_month period_key VARCHAR(32) NOT NULL;
