-- 복습 2단계 전환(DEV-412): 폴더 진척도를 "최고 안정성(max_stability)" 기준으로 재정의한다.
-- review_log 는 grade·overdue_days 만 남겨 과거 stability 를 복원할 수 없으므로,
-- 기존 행은 현재 stability 로 백필한다(가용한 최선의 근사). 이후 채점마다
-- max_stability = GREATEST(max_stability, 새 stability) 로 애플리케이션이 유지한다.
ALTER TABLE review_card ADD COLUMN max_stability DOUBLE NULL;

UPDATE review_card SET max_stability = stability;
