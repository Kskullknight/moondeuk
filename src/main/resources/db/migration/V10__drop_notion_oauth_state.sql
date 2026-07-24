-- OAuth state를 DB 행에서 HMAC 서명 토큰으로 전환하면서 저장 테이블 제거
DROP TABLE notion_oauth_state;
